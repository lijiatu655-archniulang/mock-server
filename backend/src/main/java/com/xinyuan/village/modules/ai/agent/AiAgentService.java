package com.xinyuan.village.modules.ai.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xinyuan.village.common.i18n.LangContext;
import com.xinyuan.village.common.util.Times;
import com.xinyuan.village.config.AiProperties;
import com.xinyuan.village.modules.ai.llm.LlmClient;
import com.xinyuan.village.modules.ai.llm.LlmMessage;
import com.xinyuan.village.modules.family.FamilyMapper;
import com.xinyuan.village.modules.family.entity.FamilyMember;
import com.xinyuan.village.modules.gov.GovMapper;
import com.xinyuan.village.modules.gov.entity.GovApply;
import com.xinyuan.village.modules.gov.entity.GovItem;
import com.xinyuan.village.modules.request.RequestMapper;
import com.xinyuan.village.modules.request.entity.BizRequest;
import com.xinyuan.village.modules.user.UserMapper;
import com.xinyuan.village.modules.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 新源小贾 AI Agent 帮办编排服务：
 * 1. query_my_progress  —— 查当前用户自己的办件与诉求真实进度
 * 2. draft_request      —— 对话提取要素并生成可一键预填的诉求/报修/咨询单
 * 3. match_family_gov   —— 结合家庭成员信息匹配高龄补贴/医保等政务事项并预填表单
 *
 * 所有工具均具备「大模型结构化提取 + 本地确定性规则」双兜底，断网或超时也能稳定演示。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiAgentService {

    private final GovMapper govMapper;
    private final RequestMapper requestMapper;
    private final FamilyMapper familyMapper;
    private final UserMapper userMapper;
    private final LlmClient llmClient;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper;

    private static final Map<String, String> APPLY_STATUS = Map.ofEntries(
            Map.entry("DRAFT", "草稿"), Map.entry("SUBMITTED", "已提交"), Map.entry("ACCEPTED", "已受理"),
            Map.entry("SUPPLEMENT", "待补正"), Map.entry("APPROVED", "已核准"), Map.entry("PAID", "已缴费"),
            Map.entry("COMPLETED", "已办结"), Map.entry("REJECTED", "已驳回"), Map.entry("CANCELED", "已撤销"));

    private static final Map<String, String> REQUEST_STATUS = Map.ofEntries(
            Map.entry("PENDING", "待受理"), Map.entry("ACCEPTED", "已受理"), Map.entry("PROCESSING", "办理中"),
            Map.entry("COMPLETED", "已办结"), Map.entry("CLOSED", "已关闭"), Map.entry("RATED", "已评价"));

    private static final Pattern LOCATION_PATTERN = Pattern.compile(
            "([一二三四五六七八九十0-9]+组\\s*[0-9一二三四五六七八九十]*号?[东西南北]?侧?|[一二三四五六七八九十0-9]+队[0-9号东西南北侧]*|村[部口东面西面南面北面头尾][^\u0000，。！？、\\s]{0,12}|[东|西|南|北]头[^\u0000，。！？、\\s]{0,10})");

    private static final Pattern PHONE_PATTERN = Pattern.compile("1[3-9]\\d{9}");

    public record AgentPlan(
            String tool,
            String toolLabel,
            String promptContext,
            String fallbackText,
            Map<String, Object> action,
            List<Map<String, Object>> trace,
            List<String> followUps
    ) {
        public static AgentPlan none() {
            return new AgentPlan(null, null, "", "", null, List.of(), List.of());
        }

        public boolean hasTool() {
            return tool != null && !tool.isBlank();
        }
    }

    /** 在聊天流程中自动识别是否触发 Agent 帮办工具 */
    public AgentPlan plan(String userId, String question) {
        if (userId == null || userId.isBlank() || question == null || question.isBlank()) {
            return AgentPlan.none();
        }
        String q = question.trim();
        try {
            if (isProgressQuery(q)) {
                return handleProgressQuery(userId, q);
            }
            if (isRequestDraftIntent(q)) {
                return handleRequestDraft(userId, q);
            }
            if (isFamilyGovIntent(q)) {
                return handleFamilyGovMatch(userId, q);
            }
        } catch (Exception e) {
            log.warn("ai agent plan degraded safely: {}", e.getMessage());
        }
        return AgentPlan.none();
    }

    /** 显式 Agent 执行入口：POST /api/v1/ai/agent/exec */
    public Map<String, Object> exec(String userId, String action, String question, Map<String, Object> params) {
        String q = question == null ? "" : question.trim();
        AgentPlan plan;
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if ("query_my_progress".equals(act) || "progress".equals(act)) {
            plan = handleProgressQuery(userId, q.isEmpty() ? "查我的办件和诉求进度" : q);
        } else if ("draft_request".equals(act) || "request_draft".equals(act)) {
            plan = handleRequestDraft(userId, q.isEmpty() ? "反映村里路灯问题" : q);
        } else if ("match_family_gov".equals(act) || "gov_apply_draft".equals(act)) {
            plan = handleFamilyGovMatch(userId, q.isEmpty() ? "高龄补贴资格匹配" : q);
        } else {
            plan = plan(userId, q);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("matched", plan.hasTool());
        out.put("tool", plan.tool());
        out.put("toolLabel", plan.toolLabel());
        out.put("reply", plan.hasTool() ? plan.fallbackText() : "未匹配到具体帮办动作，您可以直接提问或描述需要办理的事项。");
        out.put("agentAction", plan.action());
        out.put("trace", plan.hasTool() ? plan.trace() : buildDefaultTrace(0, false));
        out.put("followUps", plan.followUps());
        return out;
    }

    /** 为普通 RAG 政策问答生成标准化推理依据链 */
    public List<Map<String, Object>> buildDefaultTrace(int refCount, boolean usedLlm) {
        boolean ko = LangContext.isKo();
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step(1,
                ko ? "의도 분석" : "意图识别",
                ko ? "마을 정책·민원 질의로 판별" : "识别为本地村务政策咨询"));
        steps.add(step(2,
                ko ? "로컬 지식 검색(RAG)" : "本地知识库检索",
                refCount > 0
                        ? (ko ? "정책·업무 근거 " + refCount + "건 검색 완료" : "BM25 命中本地政策与事项依据 " + refCount + " 条")
                        : (ko ? "일치하는 로컬 근거 없음(허위 답변 방지)" : "未命中本地资料，触发防幻觉保守策略")));
        steps.add(step(3,
                ko ? "답변 생성" : "防幻觉生成",
                usedLlm
                        ? (ko ? "대형 모델이 근거 기반으로 답변 생성" : "大模型基于检索依据生成口语化答复")
                        : (ko ? "로컬 정책 규칙 엔진으로 안정 응답" : "本地政策规则引擎快速稳定响应")));
        return steps;
    }

    // ==================== 1. 进度查询工具 ====================

    private boolean isProgressQuery(String q) {
        String s = q.toLowerCase(Locale.ROOT);
        boolean hasProgressWord = s.contains("进度") || s.contains("办到哪") || s.contains("处理得怎么样")
                || s.contains("修好了吗") || s.contains("修了吗") || s.contains("受理了吗") || s.contains("批了吗")
                || s.contains("审核结果") || s.contains("我的办件") || s.contains("我的诉求") || s.contains("查一下我")
                || s.contains("查我") || s.contains("진행") || s.contains("처리 상태");
        boolean hasTargetWord = s.contains("办件") || s.contains("诉求") || s.contains("报修") || s.contains("申请")
                || s.contains("进度") || s.contains("路灯") || s.contains("医保") || s.contains("补贴")
                || s.contains("民원") || s.contains("민원") || s.contains("요청");
        return hasProgressWord && hasTargetWord;
    }

    private AgentPlan handleProgressQuery(String userId, String question) {
        boolean ko = LangContext.isKo();
        List<GovApply> applies = govMapper.listApplies(userId, "");
        List<BizRequest> requests = requestMapper.list(userId, "");

        long processingApplies = applies.stream()
                .filter(a -> Set.of("SUBMITTED", "ACCEPTED", "SUPPLEMENT", "APPROVED", "PAID").contains(a.getStatus()))
                .count();
        long supplementApplies = applies.stream().filter(a -> "SUPPLEMENT".equals(a.getStatus())).count();
        long processingRequests = requests.stream()
                .filter(r -> Set.of("PENDING", "ACCEPTED", "PROCESSING").contains(r.getStatus()))
                .count();

        List<Map<String, Object>> items = new ArrayList<>();
        // 优先展示最近 2 条办件 + 最近 2 条诉求（最多 4 条，按业务可读性排序）
        for (int i = 0; i < Math.min(2, applies.size()); i++) {
            GovApply a = applies.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("kind", "apply");
            row.put("kindLabel", ko ? "민원" : "办件");
            row.put("id", a.getId());
            row.put("no", a.getApplyNo());
            row.put("title", a.getItemShortName() != null && !a.getItemShortName().isBlank() ? a.getItemShortName() : a.getItemName());
            row.put("status", a.getStatus());
            row.put("statusLabel", APPLY_STATUS.getOrDefault(a.getStatus(), a.getStatus()));
            row.put("time", Times.minute(a.getCreatedAt()));
            row.put("route", "/pages/gov/apply-detail?id=" + a.getId());
            items.add(row);
        }
        for (int i = 0; i < Math.min(2, requests.size()); i++) {
            BizRequest r = requests.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("kind", "request");
            row.put("kindLabel", ko ? "요청" : "诉求");
            row.put("id", r.getId());
            row.put("no", r.getRequestNo());
            row.put("title", r.getTitle());
            row.put("status", r.getStatus());
            row.put("statusLabel", REQUEST_STATUS.getOrDefault(r.getStatus(), r.getStatus()));
            row.put("time", Times.minute(r.getCreatedAt()));
            row.put("route", "/pages/request/detail?id=" + r.getId());
            items.add(row);
        }

        StringBuilder ctx = new StringBuilder();
        ctx.append("【个人业务工具查询结果（已按当前登录用户权限隔离）】\n");
        ctx.append("该用户共有政务办件 ").append(applies.size()).append(" 件（办理中 ").append(processingApplies)
                .append(" 件，待补正 ").append(supplementApplies).append(" 件）；共有诉求建议 ")
                .append(requests.size()).append(" 件（办理中 ").append(processingRequests).append(" 件）。\n");
        for (Map<String, Object> it : items) {
            ctx.append("- [").append(it.get("kindLabel")).append("] ").append(it.get("title"))
                    .append("（单号：").append(it.get("no")).append("，状态：").append(it.get("statusLabel"))
                    .append("，提交时间：").append(it.get("time")).append("）\n");
        }

        StringBuilder fallback = new StringBuilder();
        if (ko) {
            fallback.append("회원님의 민원 및 요청 진행 상황을 조회했습니다.\n\n");
            fallback.append("1. 정무 민원: 총 ").append(applies.size()).append("건 (처리 중 ").append(processingApplies).append("건");
            if (supplementApplies > 0) fallback.append(", 서류 보완 필요 ").append(supplementApplies).append("건");
            fallback.append(")\n");
            fallback.append("2. 마을 요청: 총 ").append(requests.size()).append("건 (처리 중 ").append(processingRequests).append("건)\n\n");
            fallback.append("아래 카드에서 항목을 눌러 상세 진행 상황과 타임라인을 바로 확인하세요.");
        } else {
            fallback.append("已为您查到最新的个人办理进度：\n\n");
            fallback.append("1. 政务办件：共 ").append(applies.size()).append(" 件，其中办理中 ").append(processingApplies).append(" 件");
            if (supplementApplies > 0) fallback.append("（有 ").append(supplementApplies).append(" 件待补正材料，建议优先处理）");
            fallback.append("。\n");
            fallback.append("2. 诉求建议：共 ").append(requests.size()).append(" 件，其中办理中 ").append(processingRequests).append(" 件。\n\n");
            if (items.isEmpty()) {
                fallback.append("您目前还没有提交过办件或诉求，有需要可以直接跟我说，我帮您填表办理。");
            } else {
                fallback.append("您可以直接点击下方卡片查看任意一条的详细办理时间轴或进行催办、评价。");
            }
        }

        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "progress_list");
        action.put("badge", ko ? "AI 조회 완료" : "AI 帮办 · 进度直查");
        action.put("title", ko ? "나의 민원·요청 최신 현황" : "我的办件与诉求最新进度");
        action.put("summary", ko
                ? "민원 " + applies.size() + "건 · 요청 " + requests.size() + "건"
                : "办件 " + applies.size() + " 件（办理中 " + processingApplies + "）· 诉求 " + requests.size() + " 件（办理中 " + processingRequests + "）");
        action.put("items", items);
        action.put("appliesRoute", "/pages/gov/applies");
        action.put("requestsRoute", "/pages/request/list");

        List<Map<String, Object>> trace = List.of(
                step(1, ko ? "의도 분석" : "意图识别",
                        ko ? "개인 민원/요청 진행 조회로 판별" : "识别为「个人进度查询」Agent 任务"),
                step(2, ko ? "업무 도구 실행" : "调用业务工具",
                        ko ? "query_my_progress 호출: 민원 " + applies.size() + "건, 요청 " + requests.size() + "건 조회"
                                : "执行 query_my_progress：安全查询本人办件 " + applies.size() + " 件、诉求 " + requests.size() + " 件"),
                step(3, ko ? "결과 카드 생성" : "生成交互卡片",
                        ko ? "상세 이동 가능한 진행 카드 생성 완료" : "生成可一键跳转详情的进度卡片")
        );

        List<String> followUps = ko
                ? List.of("가로등이 고장났는데 신고해 주세요", "우리 집 어르신 고령수당 신청할 수 있나요?")
                : List.of("三组26号东侧路灯坏了帮我报修", "看看我家老人能不能办高龄补贴");

        return new AgentPlan("query_my_progress", "个人进度直查", ctx.toString(), fallback.toString(), action, trace, followUps);
    }

    // ==================== 2. 对话预填诉求/报修工具 ====================

    private boolean isRequestDraftIntent(String q) {
        String s = q.toLowerCase(Locale.ROOT);
        boolean hasIssue = s.contains("路灯") || s.contains("垃圾") || s.contains("漏水") || s.contains("停水")
                || s.contains("停电") || s.contains("积水") || s.contains("水渠") || s.contains("修路")
                || s.contains("路面") || s.contains("坑洼") || s.contains("异味") || s.contains("噪音")
                || s.contains("邻里") || s.contains("纠纷") || s.contains("报修") || s.contains("投诉")
                || s.contains("反映") || s.contains("举报") || s.contains("提个建议") || s.contains("提建议")
                || s.contains("提交诉求") || s.contains("帮我写诉求") || s.contains("帮我填")
                || s.contains("가로등") || s.contains("고장") || s.contains("쓰레기") || s.contains("민원 접수") || s.contains("신고");
        boolean asksPolicyOnly = s.contains("怎么提交") || s.contains("流程是什么") || s.contains("多久回复");
        return hasIssue && !asksPolicyOnly;
    }

    private AgentPlan handleRequestDraft(String userId, String question) {
        boolean ko = LangContext.isKo();
        User user = userMapper.findById(userId);
        String defaultPhone = user != null && user.getPhone() != null ? user.getPhone() : "";
        String defaultHouse = user != null && user.getHouseNo() != null ? user.getHouseNo() : "";

        Map<String, String> extracted = extractRequestWithLlmOrRules(question, defaultPhone, defaultHouse);
        String reqType = extracted.getOrDefault("type", "appeal");
        if (!Set.of("appeal", "consult", "suggestion").contains(reqType)) reqType = "appeal";
        String typeLabel = switch (reqType) {
            case "consult" -> ko ? "상담·대행" : "咨询帮办";
            case "suggestion" -> ko ? "의견·건의" : "意见建议";
            default -> ko ? "요구·건의" : "诉求建议";
        };
        String route = switch (reqType) {
            case "consult" -> "/pages/request/consult/index";
            case "suggestion" -> "/pages/request/suggest/index";
            default -> "/pages/request/appeal/index";
        };

        String title = extracted.getOrDefault("title", buildFallbackRequestTitle(question));
        String content = extracted.getOrDefault("content", question);
        String location = extracted.getOrDefault("location", "");
        String contactPhone = extracted.getOrDefault("contactPhone", defaultPhone);

        Map<String, Object> prefill = new LinkedHashMap<>();
        prefill.put("kind", "request");
        prefill.put("type", reqType);
        prefill.put("title", title);
        prefill.put("content", content);
        prefill.put("location", location);
        prefill.put("contactPhone", contactPhone);

        List<Map<String, String>> previewFields = new ArrayList<>();
        previewFields.add(kv(ko ? "유형" : "诉求类型", typeLabel));
        previewFields.add(kv(ko ? "제목" : "诉求标题", title));
        if (!location.isBlank()) previewFields.add(kv(ko ? "위치" : "事发地点", location));
        if (!contactPhone.isBlank()) previewFields.add(kv(ko ? "연락처" : "联系电话", contactPhone));

        StringBuilder ctx = new StringBuilder();
        ctx.append("【AI 帮办工具已自动拟好诉求表单草稿】\n")
                .append("类型：").append(typeLabel).append("\n")
                .append("标题：").append(title).append("\n")
                .append("内容：").append(content).append("\n")
                .append("地点：").append(location.isBlank() ? "（待补充）" : location).append("\n")
                .append("联系电话：").append(contactPhone.isBlank() ? "（待补充）" : contactPhone).append("\n")
                .append("请用简洁亲切的话告知村民：已帮您把这份诉求整理成草稿，点击下方「一键带入去提交」卡片核对（还可补拍现场照片）后即可直接发给村网格员。");

        String fallback = ko
                ? "말씀하신 내용을 바탕으로 민원 요청 초안을 작성했습니다.\n\n1. 제목: 「" + title + "」\n2. 위치: "
                + (location.isBlank() ? "직접 보완 가능" : location)
                + "\n\n아래 카드의 「자동 입력 후 제출하기」를 누르면 양식이 자동으로 채워지며, 현장 사진을 추가해 바로 제출할 수 있습니다."
                : "我已帮您把这件事整理成了「" + typeLabel + "」草稿：\n\n1. 标题：「" + title + "」\n2. 地点："
                + (location.isBlank() ? "未识别到具体位置，跳转后可补充" : location)
                + "\n3. 联系电话：" + (contactPhone.isBlank() ? "跳转后可填写" : contactPhone)
                + "\n\n点击下方卡片的「一键带入去提交」，表单会自动填好，您核对一下（也可补拍现场照片）就能直接派给网格员处理。";

        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "request_draft");
        action.put("badge", ko ? "AI 자동 작성" : "AI 帮办 · 对话预填");
        action.put("title", ko ? "요청 초안이 준비되었습니다" : "已为您拟好" + typeLabel + "草稿");
        action.put("subtitle", title);
        action.put("fields", previewFields);
        action.put("buttonText", ko ? "자동 입력 후 제출하기" : "一键带入去提交");
        action.put("route", route);
        action.put("prefill", prefill);

        List<Map<String, Object>> trace = List.of(
                step(1, ko ? "의도 분석" : "意图识别",
                        ko ? "마을 민원/수리 신고 의도로 판별" : "识别为「对话填表 · 诉求报修」Agent 任务"),
                step(2, ko ? "핵심 요소 추출" : "结构化要素抽取",
                        ko ? "제목·위치·연락처 추출 완료" : "执行 draft_request：提取标题、地点" + (contactPhone.isBlank() ? "" : "并关联本人联系电话")),
                step(3, ko ? "원클릭 양식 연결" : "生成一键预填卡",
                        ko ? "요청 제출 페이지 자동 입력 파라미터 준비 완료" : "生成直达表单页的预填卡片，无需老人手动打字")
        );

        List<String> followUps = ko
                ? List.of("내 요청 진행 상황 조회해 줘", "우리 집 어르신 고령수당 신청할 수 있나요?")
                : List.of("查一下我的诉求办理进度", "村党群服务中心电话是多少？");

        return new AgentPlan("draft_request", "对话预填诉求单", ctx.toString(), fallback, action, trace, followUps);
    }

    private Map<String, String> extractRequestWithLlmOrRules(String question, String defaultPhone, String defaultHouse) {
        Map<String, String> out = new LinkedHashMap<>();
        // 先跑本地确定性规则作为可靠基线
        String lower = question.toLowerCase(Locale.ROOT);
        String ruleType = "appeal";
        if (lower.contains("建议") || lower.contains("想法") || lower.contains("建言") || lower.contains("건의")) {
            ruleType = "suggestion";
        } else if (lower.contains("咨询") || lower.contains("问一下") || lower.contains("상담")) {
            ruleType = "consult";
        }
        String ruleLocation = "";
        Matcher lm = LOCATION_PATTERN.matcher(question);
        if (lm.find()) ruleLocation = lm.group(1).trim();
        else if ((question.contains("我家") || question.contains("家门口") || question.contains("门口")) && !defaultHouse.isBlank()) {
            ruleLocation = defaultHouse;
        }

        String rulePhone = defaultPhone;
        Matcher pm = PHONE_PATTERN.matcher(question);
        if (pm.find()) rulePhone = pm.group();

        out.put("type", ruleType);
        out.put("title", buildFallbackRequestTitle(question));
        out.put("content", question);
        out.put("location", ruleLocation);
        out.put("contactPhone", rulePhone);

        // 若大模型可用，尝试用 LLM 精炼结构化字段，任何失败静默沿用规则基线
        boolean ko = LangContext.isKo();
        if (aiProperties.usable()) {
            try {
                String prompt = ko
                        ? """
                          당신은 마을 민원 요소 추출기입니다. 한 줄의 유효한 JSON만 출력하고 Markdown 코드 블록이나 설명을 쓰지 마세요.
                          모든 텍스트(title, location, content)는 순수 조선어로만 작성하고 한자나 중국어를 섞지 마세요.
                          필드: {"type":"appeal|consult|suggestion","title":"18자 이내 명확한 제목","location":"위치, 미언급 시 빈 문자열","content":"정리된 간결한 상황 설명"}
                          """
                        : """
                          你是村务诉求要素抽取器。只输出一行合法 JSON，不要 Markdown 代码块，不要解释。
                          字段：{"type":"appeal|consult|suggestion","title":"18字以内清晰标题","location":"地点，未提及填空串","content":"整理后的简洁情况描述"}
                          """;
                String raw = llmClient.chat(List.of(
                        LlmMessage.system(prompt),
                        LlmMessage.user(question)));
                JsonNode node = parseFirstJson(raw);
                if (node != null && node.isObject()) {
                    String t = node.path("type").asText("");
                    if (Set.of("appeal", "consult", "suggestion").contains(t)) out.put("type", t);
                    String title = node.path("title").asText("").trim();
                    if (!title.isEmpty() && title.length() <= 40) out.put("title", title);
                    String loc = node.path("location").asText("").trim();
                    if (!loc.isEmpty()) out.put("location", loc);
                    String content = node.path("content").asText("").trim();
                    if (!content.isEmpty()) out.put("content", content);
                }
            } catch (Exception e) {
                log.debug("llm request extract fallback to rules: {}", e.getMessage());
            }
        }
        return out;
    }

    /** 批量翻译 AI 历史对话与帮办卡片文案（支持 ko / zh，大模型按分片对象映射翻译 + 降级兜底） */
    public Map<String, Object> translateTexts(List<String> texts, String targetLang) {
        String target = "ko".equalsIgnoreCase(targetLang) ? "ko" : "zh";
        if (texts == null || texts.isEmpty()) {
            return Map.of("targetLang", target, "translations", List.of(), "degraded", false);
        }
        int limit = Math.min(texts.size(), 60);
        List<String> sourceList = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            String s = texts.get(i);
            sourceList.add(s == null ? "" : s);
        }

        List<String> result = new ArrayList<>(sourceList);
        List<Integer> needIdx = new ArrayList<>();
        List<String> needTexts = new ArrayList<>();
        for (int i = 0; i < sourceList.size(); i++) {
            String s = sourceList.get(i).trim();
            if (s.isEmpty() || isPureAsciiOrDigits(s)) continue;
            if ("ko".equals(target) && isMostlyKorean(s)) continue;
            if ("zh".equals(target) && !hasHangul(s)) continue;
            needIdx.add(i);
            needTexts.add(sourceList.get(i));
        }

        boolean degraded = false;
        if (!needTexts.isEmpty()) {
            if (aiProperties.usable()) {
                int batchSize = 12;
                for (int start = 0; start < needTexts.size(); start += batchSize) {
                    int end = Math.min(start + batchSize, needTexts.size());
                    Map<String, String> batchInput = new LinkedHashMap<>();
                    for (int j = start; j < end; j++) {
                        batchInput.put(String.valueOf(j - start), needTexts.get(j));
                    }
                    try {
                        String inputJson = objectMapper.writeValueAsString(batchInput);
                        String sys = "ko".equals(target)
                                ? """
                                  당신은 중국 연변 조선족 마을 정무 서비스 전문 번역가입니다.
                                  입력으로 주어지는 JSON 객체({"0":"...","1":"..."})의 모든 값을 자연스럽고 정중한 순수 조선어(한글)로 번역해 같은 키의 JSON 객체로만 출력하세요.
                                  규칙:
                                  1. Markdown 코드블록이나 설명 없이 유효한 JSON 객체만 출력하세요.
                                  2. 전화번호, 날짜, 숫자, 코드(GJ003 등)는 유지하고 한자나 중국어는 절대 남기지 마세요.
                                  3. 줄바꿈(\\n) 구조를 최대한 유지하세요.
                                  """
                                : """
                                  你是村务政务服务专业翻译官。将输入的 JSON 对象({"0":"...","1":"..."})中的每一个值准确翻译为自然朴实的简体中文，并输出相同键名的 JSON 对象。
                                  规则：
                                  1. 只输出合法 JSON 对象（不要 Markdown 代码块、不要解释）。
                                  2. 保留电话号码、日期、数字与事项编号，保持原有换行结构。
                                  """;
                        String raw = llmClient.chat(List.of(LlmMessage.system(sys), LlmMessage.user(inputJson)));
                        JsonNode obj = parseFirstJson(raw);
                        if (obj != null && obj.isObject()) {
                            for (int j = start; j < end; j++) {
                                String translated = obj.path(String.valueOf(j - start)).asText("").trim();
                                if (!translated.isEmpty()) {
                                    result.set(needIdx.get(j), translated);
                                } else {
                                    degraded = true;
                                }
                            }
                        } else {
                            degraded = true;
                        }
                    } catch (Exception e) {
                        log.warn("ai translateTexts batch degraded: {}", e.getMessage());
                        degraded = true;
                    }
                }
            } else {
                degraded = true;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("targetLang", target);
        out.put("translations", result);
        out.put("degraded", degraded);
        return out;
    }

    private JsonNode parseFirstJsonArray(String raw) {
        if (raw == null || raw.isBlank()) return null;
        int start = raw.indexOf('[');
        int end = raw.lastIndexOf(']');
        if (start < 0 || end <= start) return null;
        try {
            return objectMapper.readTree(raw.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean hasHangul(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '\uAC00' && c <= '\uD7A3') || (c >= '\u1100' && c <= '\u11FF')) return true;
        }
        return false;
    }

    private static boolean hasCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4E00' && c <= '\u9FFF') return true;
        }
        return false;
    }

    private static boolean isMostlyKorean(String s) {
        return hasHangul(s) && !hasCjk(s);
    }

    private static boolean isPureAsciiOrDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) return false;
        }
        return true;
    }

    private String buildFallbackRequestTitle(String question) {
        String s = question.replaceAll("^(你好|请问|帮我|我想|麻烦|反映一下|报修一下|提交一个|提交)", "")
                .replaceAll("[，。！？、\\s]+$", "").trim();
        if (s.isEmpty()) return "村务诉求反映";
        if (s.contains("路灯")) return "反映村内路灯故障问题";
        if (s.contains("垃圾")) return "反映村内垃圾清运问题";
        if (s.contains("漏水") || s.contains("停水")) return "反映供水异常问题";
        if (s.contains("水渠")) return "反映农田水渠清理问题";
        return s.length() > 18 ? s.substring(0, 18) : s;
    }

    // ==================== 3. 家庭成员资格匹配与政务一键申报工具 ====================

    private boolean isFamilyGovIntent(String q) {
        String s = q.toLowerCase(Locale.ROOT);
        boolean mentionsApplyAction = s.contains("帮我办") || s.contains("帮家人") || s.contains("帮爸妈")
                || s.contains("帮老人") || s.contains("家里老人") || s.contains("我家老人") || s.contains("家人")
                || s.contains("家庭成员") || s.contains("能不能办") || s.contains("能不能领") || s.contains("符合条件")
                || s.contains("在线申报") || s.contains("帮我申报") || s.contains("一键申报") || s.contains("预填")
                || s.contains("가족") || s.contains("어르신") || s.contains("신청할 수") || s.contains("대리 신청");
        boolean mentionsGovItem = s.contains("高龄补贴") || s.contains("补贴") || s.contains("医保")
                || s.contains("养老") || s.contains("独生子女") || s.contains("出生证明") || s.contains("就业登记")
                || s.contains("고령수당") || s.contains("의료보험") || s.contains("양로");
        return mentionsApplyAction && mentionsGovItem;
    }

    private AgentPlan handleFamilyGovMatch(String userId, String question) {
        boolean ko = LangContext.isKo();
        User user = userMapper.findById(userId);
        List<FamilyMember> family = familyMapper.list(userId);
        String itemCode = detectGovItemCode(question);
        GovItem item = govMapper.itemByCode(itemCode);
        if (item == null) {
            item = govMapper.itemByCode("GJ003");
            itemCode = item != null ? item.getCode() : "GJ003";
        }
        String itemName = item != null ? item.getShortName() : "高龄补贴";

        Map<String, String> fieldValues = new LinkedHashMap<>();
        List<Map<String, String>> previewFields = new ArrayList<>();
        String matchBadge;
        String matchSummary;
        String extraActionText = "";
        String extraActionRoute = "";

        if ("GJ003".equals(itemCode)) {
            FamilyMember eligible = family.stream()
                    .filter(m -> m.getAge() != null && m.getAge() >= 80)
                    .max(Comparator.comparingInt(FamilyMember::getAge))
                    .orElse(null);
            FamilyMember eldest = family.stream()
                    .filter(m -> m.getAge() != null)
                    .max(Comparator.comparingInt(FamilyMember::getAge))
                    .orElse(null);

            if (eligible != null) {
                int birthYear = LocalDate.now().getYear() - eligible.getAge();
                String birthGuess = birthYear + "-01-01";
                fieldValues.put("老人姓名", nvl(eligible.getName()));
                if (eligible.getIdCardMasked() != null && !eligible.getIdCardMasked().isBlank()) {
                    fieldValues.put("身份证号", eligible.getIdCardMasked());
                }
                fieldValues.put("出生日期", birthGuess);

                matchBadge = ko ? "자격 충족" : "已匹配符合条件成员";
                matchSummary = ko
                        ? "가족 구성원 " + eligible.getName() + "(" + eligible.getAge() + "세)님이 80세 이상 고령수당 조건에 해당합니다."
                        : "已从家庭成员档案匹配到「" + eligible.getName() + "」（" + nvl(eligible.getRelation(), "家人")
                        + "，" + eligible.getAge() + " 岁），符合年满 80 周岁高龄补贴申领条件！";
                previewFields.add(kv(ko ? "대상 어르신" : "匹配成员", eligible.getName() + "（" + eligible.getAge() + "岁）"));
                previewFields.add(kv(ko ? "예상 생년월일" : "预填出生日期", birthGuess + (ko ? " (확인 필요)" : "（可核对修改）")));
                if (fieldValues.containsKey("身份证号")) {
                    previewFields.add(kv(ko ? "신분증 번호" : "预填证件号", fieldValues.get("身份证号")));
                }
            } else if (!family.isEmpty()) {
                matchBadge = ko ? "연령 확인 필요" : "当前暂无满 80 岁成员";
                String eldestInfo = eldest != null
                        ? eldest.getName() + "（" + eldest.getAge() + "岁）"
                        : family.get(0).getName();
                matchSummary = ko
                        ? "등록된 가족 " + family.size() + "명 중 만 80세 이상 어르신이 없습니다(최고령: " + eldestInfo + "). 가족 정보를 보완하거나 직접 신청할 수 있습니다."
                        : "已检索您登记的 " + family.size() + " 位家庭成员（最高龄为 " + eldestInfo + "），暂未发现满 80 周岁老人。如家中另有高龄老人，可先完善家庭成员档案或直接进入申报表填写。";
                previewFields.add(kv(ko ? "등록 가족 수" : "已登记成员", family.size() + " 人"));
                previewFields.add(kv(ko ? "신청 조건" : "政策门槛", ko ? "만 80세 이상 본촌 호적" : "年满 80 周岁本村户籍老人"));
                extraActionText = ko ? "가족 구성원 관리" : "去完善家庭成员";
                extraActionRoute = "/pages/family/index";
            } else {
                matchBadge = ko ? "가족 정보 미등록" : "尚未登记家庭成员";
                matchSummary = ko
                        ? "등록된 가족 구성원이 없어 자동 자격 확인이 어렵습니다. 가족 구성원을 먼저 추가하거나 바로 신청서를 작성해 보세요."
                        : "您还没有在「家庭成员」里登记家中老人信息。建议先登记老人信息方便以后代办，或直接点击下方按钮进入高龄补贴申报表填写。";
                previewFields.add(kv(ko ? "신청 사항" : "匹配事项", itemName));
                previewFields.add(kv(ko ? "신청 조건" : "政策门槛", ko ? "만 80세 이상 본촌 호적" : "年满 80 周岁本村户籍老人"));
                extraActionText = ko ? "가족 구성원 추가" : "去添加家庭成员";
                extraActionRoute = "/pages/family/index";
            }
        } else {
            // 医保/养老/独生子女证/出生证明/就业登记：自动结合本人或首位家庭成员信息预填
            String personName = user != null ? nvl(user.getName()) : "";
            String phone = user != null ? nvl(user.getPhone()) : "";
            FamilyMember firstMember = family.isEmpty() ? null : family.get(0);
            if ((question.contains("爸") || question.contains("妈") || question.contains("老人") || question.contains("家人") || question.contains("孩子"))
                    && firstMember != null) {
                personName = nvl(firstMember.getName(), personName);
                if (firstMember.getPhone() != null && !firstMember.getPhone().isBlank()) phone = firstMember.getPhone();
            }

            if ("YB001".equals(itemCode)) {
                fieldValues.put("参保人姓名", personName);
                fieldValues.put("参保年度", String.valueOf(LocalDate.now().getYear()));
                fieldValues.put("联系电话", phone);
            } else if ("YL002".equals(itemCode)) {
                fieldValues.put("参保人姓名", personName);
                fieldValues.put("联系电话", phone);
            } else if ("DZ004".equals(itemCode)) {
                fieldValues.put("申请人姓名", user != null ? nvl(user.getName()) : personName);
                FamilyMember child = family.stream().filter(m -> "子女".equals(m.getRelation())).findFirst().orElse(null);
                if (child != null) fieldValues.put("子女姓名", nvl(child.getName()));
            } else if ("CS005".equals(itemCode)) {
                if (user != null) fieldValues.put("母亲姓名", nvl(user.getName()));
            } else if ("JY006".equals(itemCode)) {
                fieldValues.put("姓名", personName);
            }

            matchBadge = ko ? "AI 자동 입력 준비" : "AI 帮办 · 智能预填";
            matchSummary = ko
                    ? "회원님과 가족 정보를 바탕으로 「" + itemName + "」 신청 항목을 미리 채워 두었습니다."
                    : "已结合您的实名与家庭档案，为「" + itemName + "」自动准备好预填信息，点击下方按钮核对后即可在线申报。";
            previewFields.add(kv(ko ? "신청 사항" : "申报事项", itemName));
            if (!personName.isBlank()) previewFields.add(kv(ko ? "신청인" : "预填姓名", personName));
            if (!phone.isBlank()) previewFields.add(kv(ko ? "연락처" : "预填电话", phone));
        }

        Map<String, Object> prefill = new LinkedHashMap<>();
        prefill.put("kind", "gov_apply");
        prefill.put("code", itemCode);
        prefill.put("fields", fieldValues);

        StringBuilder ctx = new StringBuilder();
        ctx.append("【个人家庭与政务匹配工具结果】\n")
                .append("匹配事项：").append(itemName).append("（编码：").append(itemCode).append("）\n")
                .append("家庭成员总数：").append(family.size()).append("\n")
                .append("匹配结论：").append(matchSummary).append("\n")
                .append("已预填字段：").append(fieldValues).append("\n")
                .append("请用温和清晰的口吻告诉村民结论，并引导点击下方「一键预填去申报」卡片（或先完善家庭成员）。");

        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "gov_apply_draft");
        action.put("badge", matchBadge);
        action.put("title", (ko ? "민원 바로 신청: " : "智能帮办 · ") + itemName);
        action.put("subtitle", matchSummary);
        action.put("fields", previewFields);
        action.put("buttonText", ko ? "자동 입력 후 신청하기" : "一键预填去申报");
        action.put("route", "/pages/gov/apply?code=" + itemCode);
        action.put("prefill", prefill);
        if (!extraActionRoute.isBlank()) {
            action.put("secondaryText", extraActionText);
            action.put("secondaryRoute", extraActionRoute);
        }

        List<Map<String, Object>> trace = List.of(
                step(1, ko ? "의도 분석" : "意图识别",
                        ko ? "가족 연계 민원 자격 확인·신청으로 판별" : "识别为「家庭资格匹配 · 政务帮办」Agent 任务"),
                step(2, ko ? "가족·업무 DB 조회" : "联动业务数据库",
                        ko ? "match_family_gov 호출: 가족 " + family.size() + "명 및 [" + itemName + "] 서식 조회"
                                : "执行 match_family_gov：检索家庭成员 " + family.size() + " 人并匹配「" + itemName + "」动态表单"),
                step(3, ko ? "서식 자동 입력 생성" : "生成预填申报卡",
                        ko ? "사전 입력 필드 " + fieldValues.size() + "개 준비 완료"
                                : "自动映射预填字段 " + fieldValues.size() + " 项，一键直达申报页")
        );

        List<String> followUps = ko
                ? List.of("내 민원 진행 상황 알려줘", "고령수당은 어떤 서류가 필요한가요?")
                : List.of("查一下我的办件进度", itemName + "需要准备哪些材料？");

        return new AgentPlan("match_family_gov", "家庭资格匹配与帮办", ctx.toString(), matchSummary, action, trace, followUps);
    }

    private String detectGovItemCode(String q) {
        String s = q.toLowerCase(Locale.ROOT);
        if (s.contains("高龄") || s.contains("老人") || s.contains("补贴") || s.contains("고령")) return "GJ003";
        if (s.contains("医保") || s.contains("医疗") || s.contains("의료보험")) return "YB001";
        if (s.contains("养老") || s.contains("양로")) return "YL002";
        if (s.contains("独生") || s.contains("외동")) return "DZ004";
        if (s.contains("出生") || s.contains("新生儿")) return "CS005";
        if (s.contains("就业") || s.contains("工作")) return "JY006";
        return "GJ003";
    }

    private JsonNode parseFirstJson(String raw) {
        if (raw == null || raw.isBlank()) return null;
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return objectMapper.readTree(raw.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, Object> step(int index, String title, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", index);
        m.put("title", title);
        m.put("detail", detail);
        m.put("status", "done");
        return m;
    }

    private static Map<String, String> kv(String label, String value) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("value", value);
        return m;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    private static String nvl(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s;
    }
}
