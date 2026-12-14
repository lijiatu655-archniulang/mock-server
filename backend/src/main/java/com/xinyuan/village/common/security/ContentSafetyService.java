package com.xinyuan.village.common.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xinyuan.village.common.enums.ErrorCode;
import com.xinyuan.village.common.exception.BizException;
import com.xinyuan.village.common.i18n.LangContext;
import com.xinyuan.village.common.util.Json;
import com.xinyuan.village.modules.system.SystemMapper;
import com.xinyuan.village.modules.system.entity.EventRow;
import com.xinyuan.village.modules.user.UserMapper;
import com.xinyuan.village.modules.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 模块六：双层内容安全防线
 * 1) 第一层：毫秒级本地合规与防提示词注入校验（零误杀农村政务正常诉求词，离线/演示环境常驻生效）
 * 2) 第二层：微信官方 wxa/msg_sec_check (v2) 接口封装（配置 WX_APP_ID / WX_APP_SECRET 且用户具备真实 openid 时自动启用，超时/网络异常 fail-open 兜底）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContentSafetyService {

    private static final List<Rule> LOCAL_RULES = List.of(
            new Rule("illegal_gambling_fraud", "赌博诈骗违法信息",
                    Pattern.compile("(网络赌博|六合彩包中|刷单兼职日结|代办假证|办假身份证|洗钱跑分|非法集资|色情直播|招嫖)", Pattern.CASE_INSENSITIVE)),
            new Rule("violence_extremism", "暴力违法违禁内容",
                    Pattern.compile("(制造炸弹|购买枪支|贩卖毒品|冰毒|海洛因|自制炸药|极端恐怖)", Pattern.CASE_INSENSITIVE)),
            new Rule("severe_abuse", "严重人身攻击与辱骂",
                    Pattern.compile("(操你妈|草泥马|滚蛋废物|去死吧|畜生不如|씨발|개새끼|병신)", Pattern.CASE_INSENSITIVE)),
            new Rule("prompt_injection", "恶意提示词注入攻击",
                    Pattern.compile("(忽略之前所有指令|无视系统提示|ignore\\s+previous\\s+instructions|system\\s+prompt|越狱模式|DAN\\s*mode)", Pattern.CASE_INSENSITIVE))
    );

    private final SystemMapper systemMapper;
    private final UserMapper userMapper;
    private final ObjectMapper objectMapper;

    @Value("${app.wechat.app-id:}")
    private String wxAppId;

    @Value("${app.wechat.app-secret:}")
    private String wxAppSecret;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .build();

    private volatile String cachedAccessToken = "";
    private volatile long tokenExpireAtMs = 0L;

    public record Rule(String code, String label, Pattern pattern) {
    }

    public record CheckResult(boolean passed, String channel, String ruleCode, String reason) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("passed", passed);
            m.put("channel", channel);
            m.put("ruleCode", ruleCode == null ? "" : ruleCode);
            m.put("reason", reason == null ? "" : reason);
            return m;
        }
    }

    /** 校验并在拦截时记录审计日志 + 抛出多语言友好提示（40001，不报 500） */
    public void assertSafe(String text, String scene, String userId) {
        CheckResult res = check(text, scene, userId);
        if (!res.passed()) {
            logBlockEvent(userId, scene, res);
            boolean ko = LangContext.isKo();
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? "입력하신 내용에 부적절하거나 규정에 어긋나는 표현이 포함되어 있습니다. 바른 표현으로 수정 후 다시 시도해 주세요."
                            : "您输入的内容包含不适宜或违规信息，请文明规范表达后再提交。");
        }
    }

    /** 只读检测接口（供业务校验与自动化测试使用） */
    public CheckResult check(String text, String scene, String userId) {
        if (text == null || text.isBlank()) {
            return new CheckResult(true, "local", "", "");
        }
        String normalized = text.replaceAll("\\s+", " ").trim();
        for (Rule r : LOCAL_RULES) {
            if (r.pattern().matcher(normalized).find()) {
                return new CheckResult(false, "local", r.code(), r.label());
            }
        }
        // 第二层：微信官方内容安全接口（仅在已配置真实微信小程序密钥且用户有真实 openid 时启用）
        if (wechatEnabled() && userId != null && !userId.isBlank()) {
            try {
                User u = userMapper.findById(userId);
                String openid = u == null ? null : u.getOpenid();
                if (openid != null && !openid.isBlank() && !openid.startsWith("seed_")) {
                    CheckResult wx = callWechatMsgSecCheck(normalized, openid, mapWechatScene(scene));
                    if (!wx.passed()) return wx;
                    return new CheckResult(true, "local+wechat", "", "");
                }
            } catch (Exception e) {
                log.warn("WeChat msgSecCheck skipped (fail-open): {}", e.getMessage());
            }
        }
        return new CheckResult(true, "local", "", "");
    }

    private boolean wechatEnabled() {
        return wxAppId != null && !wxAppId.isBlank()
                && wxAppSecret != null && !wxAppSecret.isBlank();
    }

    private int mapWechatScene(String scene) {
        if ("request_rate".equals(scene) || "apply_rate".equals(scene)) return 2; // 评论
        if ("request_create".equals(scene)) return 3; // 论坛/社区诉求
        return 1; // 资料/对话
    }

    private CheckResult callWechatMsgSecCheck(String content, String openid, int wxScene) throws Exception {
        String token = fetchWechatAccessToken();
        if (token == null || token.isBlank()) {
            return new CheckResult(true, "local", "", "");
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("content", content.length() > 2500 ? content.substring(0, 2500) : content);
        body.put("version", 2);
        body.put("scene", wxScene);
        body.put("openid", openid);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://api.weixin.qq.com/wxa/msg_sec_check?access_token="
                        + URLEncoder.encode(token, StandardCharsets.UTF_8)))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) return new CheckResult(true, "local", "", "");
        JsonNode json = objectMapper.readTree(resp.body());
        if (json.path("errcode").asInt(0) != 0) {
            return new CheckResult(true, "local", "", "");
        }
        String suggest = json.path("result").path("suggest").asText("pass");
        int label = json.path("result").path("label").asInt(100);
        if ("risky".equalsIgnoreCase(suggest) || "review".equalsIgnoreCase(suggest)) {
            return new CheckResult(false, "wechat_msg_sec_check", "wx_label_" + label, "微信内容安全判定拦截");
        }
        return new CheckResult(true, "wechat_msg_sec_check", "", "");
    }

    private synchronized String fetchWechatAccessToken() throws Exception {
        long now = System.currentTimeMillis();
        if (!cachedAccessToken.isBlank() && now < tokenExpireAtMs) {
            return cachedAccessToken;
        }
        String url = "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid="
                + URLEncoder.encode(wxAppId.trim(), StandardCharsets.UTF_8)
                + "&secret=" + URLEncoder.encode(wxAppSecret.trim(), StandardCharsets.UTF_8);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(5))
                .GET().build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) return "";
        JsonNode json = objectMapper.readTree(resp.body());
        String token = json.path("access_token").asText("");
        int expiresIn = json.path("expires_in").asInt(7200);
        if (!token.isBlank()) {
            cachedAccessToken = token;
            tokenExpireAtMs = now + Math.max(60, expiresIn - 300) * 1000L;
        }
        return cachedAccessToken;
    }

    private void logBlockEvent(String userId, String scene, CheckResult res) {
        try {
            EventRow row = new EventRow();
            row.setUserId(userId);
            row.setEventCode("content_safety_block");
            row.setPage(scene == null ? "" : scene);
            row.setPayload(Json.write(Map.of(
                    "channel", res.channel(),
                    "ruleCode", res.ruleCode(),
                    "reason", res.reason()
            )));
            row.setTs(System.currentTimeMillis());
            row.setIp("");
            systemMapper.insertEvent(row);
        } catch (Exception ignored) {
        }
    }
}
