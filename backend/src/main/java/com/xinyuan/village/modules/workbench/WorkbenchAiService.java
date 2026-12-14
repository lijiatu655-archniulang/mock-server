package com.xinyuan.village.modules.workbench;

import com.xinyuan.village.common.enums.ErrorCode;
import com.xinyuan.village.common.exception.BizException;
import com.xinyuan.village.common.i18n.LangContext;
import com.xinyuan.village.common.util.Times;
import com.xinyuan.village.config.AiProperties;
import com.xinyuan.village.modules.ai.llm.LlmClient;
import com.xinyuan.village.modules.ai.llm.LlmMessage;
import com.xinyuan.village.modules.ai.rag.RagService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 工作台 B 端 AI 助手与运营效能数据看板服务：
 * 1. generateReplyDraft —— 结合诉求内容 + 本地政策库 RAG 生成官方回复草稿（大模型 + 模板双兜底）
 * 2. generateDailyBrief —— 汇总待办诉求与 AI 热点生成今日村情治理简报（大模型 + 规则双兜底）
 * 3. analytics          —— 聚合 AI 问答、政策命中率、满意度、办件/诉求办结率与埋点活跃度
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkbenchAiService {

    private final WorkbenchMapper mapper;
    private final RagService ragService;
    private final LlmClient llmClient;
    private final AiProperties aiProperties;

    private static boolean hasHangul(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '\uAC00' && c <= '\uD7A3') || (c >= '\u1100' && c <= '\u11FF')) return true;
        }
        return false;
    }

    private static boolean hasCjk(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4E00' && c <= '\u9FFF') return true;
        }
        return false;
    }

    private static String localizeRequestType(String type, String zhLabel, boolean ko) {
        if (!ko) return zhLabel == null || zhLabel.isBlank() ? type : zhLabel;
        return switch (type == null ? "" : type) {
            case "consult" -> "상담·대행";
            case "suggestion" -> "의견·건의";
            default -> "요구·건의";
        };
    }

    public Map<String, Object> generateReplyDraft(String requestId) {
        Map<String, Object> req = mapper.requestDetail(requestId);
        if (req == null) throw new BizException(ErrorCode.PARAM_INVALID, "诉求不存在");

        boolean ko = LangContext.isKo();
        String title = str(req.get("title"));
        String content = str(req.get("content"));
        String location = str(req.get("location"));
        String type = str(req.get("type"));
        String userName = str(req.get("userName"));

        RagService.RagResult rag = RagService.RagResult.empty();
        try {
            rag = ragService.retrieve(title + " " + content);
        } catch (Exception e) {
            log.warn("workbench draft rag retrieve failed: {}", e.getMessage());
        }

        List<String> policyTitles = new ArrayList<>();
        for (Map<String, Object> ref : rag.refs()) {
            String t = str(ref.get("title"));
            if (!t.isBlank() && policyTitles.size() < 2) policyTitles.add(t);
        }

        String draft = null;
        String source = "template";
        if (aiProperties.usable()) {
            try {
                String systemPrompt = ko
                        ? "당신은 신원촌 촌위원회 행정 도우미입니다. 아래 민원 내용을 바탕으로 정중하고 명확한 공식 답변 초안을 순수 조선어로만 120자 내외로 작성하세요. 원문에 중국어가 포함되어 있더라도 반드시 자연스러운 조선어로 번역해 작성하고, 한자나 중국어를 절대 섞지 마세요. Markdown 기호도 사용하지 마세요."
                        : """
                          你是吉林省永吉县口前镇新源村村委会的政务助手，请根据村民诉求和本地参考资料，帮村干部起草一条得体、务实、有温度的官方回复草稿。
                          要求：
                          1. 控制在 80~160 字，纯文本输出，不使用 Markdown 语法。
                          2. 先回应收到并确认具体事项/地点，再说明核查或办理安排与预计反馈时限，最后留村党群服务中心电话 0432-64216888。
                          3. 若【参考资料】相关，可简洁引用政策要点；不要编造未提及的金额或承诺。
                          """;
                StringBuilder userPrompt = new StringBuilder();
                userPrompt.append("诉求标题：").append(title).append("\n")
                        .append("诉求内容：").append(content).append("\n");
                if (!location.isBlank()) userPrompt.append("地点：").append(location).append("\n");
                if (!userName.isBlank()) userPrompt.append("提交村民：").append(userName).append("\n");
                if (!rag.context().isBlank()) userPrompt.append("\n【本地参考资料】\n").append(rag.context());

                String ans = llmClient.chat(List.of(LlmMessage.system(systemPrompt), LlmMessage.user(userPrompt.toString())));
                if (ans != null && !ans.isBlank()) {
                    draft = ans.trim();
                    if (draft.length() > 480) draft = draft.substring(0, 480);
                    source = "llm";
                }
            } catch (Exception e) {
                log.warn("workbench ai reply draft fallback to template: {}", e.getMessage());
            }
        }

        if (draft == null || draft.isBlank()) {
            draft = buildFallbackReplyDraft(title, content, location, type, userName, policyTitles, ko);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("draft", draft);
        out.put("source", source);
        out.put("refsCount", policyTitles.size());
        out.put("policyRefs", policyTitles);
        return out;
    }

    public Map<String, Object> generateDailyBrief() {
        boolean ko = LangContext.isKo();
        long pending = mapper.pendingRequests();
        long today = mapper.todayRequests();
        long totalReq = mapper.totalRequests();
        long doneReq = mapper.completedRequests();
        long aiAnswers = mapper.aiAnswerCount();
        int completionRate = totalReq > 0 ? (int) Math.round(doneReq * 100.0 / totalReq) : 100;

        List<Map<String, Object>> openList = mapper.recentOpenRequests();
        List<Map<String, Object>> topQs = mapper.aiTopQuestions();

        StringBuilder dataSummary = new StringBuilder();
        dataSummary.append("待处理诉求：").append(pending).append(" 条，今日新增：").append(today)
                .append(" 条，累计办结率：").append(completionRate).append("%，AI 累计答疑：").append(aiAnswers).append(" 次。\n");
        if (!openList.isEmpty()) {
            dataSummary.append("近期未办结诉求：");
            for (Map<String, Object> r : openList) {
                dataSummary.append("「").append(str(r.get("title"))).append("」");
                String loc = str(r.get("location"));
                if (!loc.isBlank()) dataSummary.append("(").append(loc).append(")");
                dataSummary.append("；");
            }
            dataSummary.append("\n");
        }
        if (!topQs.isEmpty()) {
            dataSummary.append("村民 AI 高频咨询：");
            for (Map<String, Object> q : topQs) {
                dataSummary.append("「").append(str(q.get("question"))).append("」(").append(q.get("cnt")).append("次)；");
            }
        }

        String brief = null;
        String source = "template";
        if (aiProperties.usable()) {
            try {
                String sys = ko
                        ? "당신은 신원촌 촌무 데이터 분석 도우미입니다. 제공된 실시간 통계를 바탕으로 촌 간부용 '오늘의 마을 민원 브리핑'을 순수 조선어로만 180자 내외로 3개 항목(현황·주요 이슈·우선 조치)으로 정리하세요. 원문에 중국어가 있더라도 자연스러운 조선어로 번역하고, 한자나 중국어를 절대 섞지 마세요."
                        : """
                          你是新源村村务治理分析助手，请根据实时数据为村干部生成一份「今日村情简报」。
                          要求：控制在 180 字以内，纯文本输出（不用 Markdown），分 3 点：
                          1. 今日态势（数据概况）
                          2. 群众关注焦点（结合未办结诉求和 AI 高频咨询）
                          3. 优先处理建议（给出 1~2 条具体行动建议）
                          """;
                String ans = llmClient.chat(List.of(LlmMessage.system(sys), LlmMessage.user(dataSummary.toString())));
                if (ans != null && !ans.isBlank()) {
                    brief = ans.trim();
                    source = "llm";
                }
            } catch (Exception e) {
                log.warn("workbench ai brief fallback to template: {}", e.getMessage());
            }
        }

        if (brief == null || brief.isBlank()) {
            brief = buildFallbackBrief(pending, today, completionRate, aiAnswers, openList, topQs, ko);
        }

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("pendingRequests", pending);
        metrics.put("todayRequests", today);
        metrics.put("aiTotalAnswers", aiAnswers);
        metrics.put("completionRate", completionRate);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("brief", brief);
        out.put("source", source);
        out.put("generatedAt", Times.minute(LocalDateTime.now()));
        out.put("metrics", metrics);
        return out;
    }

    public Map<String, Object> analytics() {
        boolean ko = LangContext.isKo();
        long aiConvs = mapper.aiConversationCount();
        long aiAnswers = mapper.aiAnswerCount();
        long aiWithRefs = mapper.aiAnswersWithRefsCount();
        long fbUp = mapper.aiFeedbackUpCount();
        long fbDown = mapper.aiFeedbackDownCount();
        long fbTotal = fbUp + fbDown;
        int refHitRate = aiAnswers > 0 ? (int) Math.round(aiWithRefs * 100.0 / aiAnswers) : 0;
        Integer satisfactionRate = fbTotal > 0 ? (int) Math.round(fbUp * 100.0 / fbTotal) : null;

        List<Map<String, Object>> topQuestions = new ArrayList<>();
        for (Map<String, Object> row : mapper.aiTopQuestions()) {
            String q = str(row.get("question"));
            if (ko && (!hasHangul(q) || hasCjk(q))) continue;
            if (!ko && hasHangul(q)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("question", q);
            m.put("count", num(row.get("cnt")));
            topQuestions.add(m);
            if (topQuestions.size() >= 5) break;
        }

        Map<String, Object> ai = new LinkedHashMap<>();
        ai.put("totalConversations", aiConvs);
        ai.put("totalAnswers", aiAnswers);
        ai.put("withRefsCount", aiWithRefs);
        ai.put("refHitRate", refHitRate);
        ai.put("feedbackUp", fbUp);
        ai.put("feedbackDown", fbDown);
        ai.put("feedbackTotal", fbTotal);
        ai.put("satisfactionRate", satisfactionRate);
        ai.put("topQuestions", topQuestions);

        long reqTotal = mapper.totalRequests();
        long reqDone = mapper.completedRequests();
        int reqRate = reqTotal > 0 ? (int) Math.round(reqDone * 100.0 / reqTotal) : 100;
        long applyTotal = mapper.totalApplies();
        long applyDone = mapper.completedApplies();
        int applyRate = applyTotal > 0 ? (int) Math.round(applyDone * 100.0 / applyTotal) : 100;

        List<Map<String, Object>> reqTypes = new ArrayList<>();
        for (Map<String, Object> row : mapper.requestsByType()) {
            long cnt = num(row.get("cnt"));
            String type = str(row.get("type"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type);
            m.put("label", localizeRequestType(type, str(row.get("label")), ko));
            m.put("count", cnt);
            m.put("percent", reqTotal > 0 ? (int) Math.round(cnt * 100.0 / reqTotal) : 0);
            reqTypes.add(m);
        }

        Map<String, Object> governance = new LinkedHashMap<>();
        governance.put("requestTotal", reqTotal);
        governance.put("requestCompleted", reqDone);
        governance.put("requestCompletionRate", reqRate);
        governance.put("applyTotal", applyTotal);
        governance.put("applyCompleted", applyDone);
        governance.put("applyCompletionRate", applyRate);
        governance.put("requestByType", reqTypes);

        long totalEvents = mapper.totalEvents();
        List<Map<String, Object>> rawPages = mapper.topEventPages();
        long maxPageCnt = rawPages.stream().mapToLong(r -> num(r.get("cnt"))).max().orElse(1L);
        List<Map<String, Object>> activePages = new ArrayList<>();
        for (Map<String, Object> row : rawPages) {
            long cnt = num(row.get("cnt"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("page", str(row.get("page")));
            m.put("count", cnt);
            m.put("percent", maxPageCnt > 0 ? (int) Math.round(cnt * 100.0 / maxPageCnt) : 0);
            activePages.add(m);
        }

        Map<String, Object> events = new LinkedHashMap<>();
        events.put("totalEvents", totalEvents);
        events.put("activePages", activePages);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ai", ai);
        out.put("governance", governance);
        out.put("events", events);
        out.put("generatedAt", Times.minute(LocalDateTime.now()));
        return out;
    }

    private String buildFallbackReplyDraft(String title, String content, String location, String type,
                                           String userName, List<String> policyTitles, boolean ko) {
        if (ko) {
            String koTitle = (hasHangul(title) && !hasCjk(title)) ? "「" + title + "」 " : "";
            String koLoc = (hasHangul(location) && !hasCjk(location)) ? location + " 현장에 " : "현장에 ";
            return "주민님 안녕하세요. 접수하신 " + koTitle + "민원을 확인했습니다. "
                    + koLoc
                    + "그리드 담당자가 1영업일 이내에 현장 확인 및 처리를 진행하고 결과를 안내드리겠습니다. 급한 사항은 촌 당군민봉사센터(0432-64216888)로 연락해 주세요.";
        }
        String hello = userName.isBlank() ? "您好，" : userName + "您好，";
        String where = location.isBlank() ? "" : "（" + location + "）";
        String body;
        if ("suggestion".equals(type)) {
            body = "非常感谢您提出的宝贵建议，村两委已记录并纳入近期村务议事清单，后续办理进展会第一时间同步给您。";
        } else if ("consult".equals(type)) {
            body = policyTitles.isEmpty()
                    ? "您咨询的事项我们已安排对应专干核实具体口径，1 个工作日内为您给出准确答复。"
                    : "关于您咨询的事项，依据《" + policyTitles.get(0) + "》相关规定，村便民窗口可直接为您指导办理，您也可携带身份证和户口簿到村部一楼核对。";
        } else if (title.contains("路灯") || content.contains("路灯")) {
            body = "您反映的路灯故障已派单给村电工及片区网格员，预计 1~2 个工作日内完成现场检修恢复照明，处理完毕后将在平台同步反馈。";
        } else if (title.contains("垃圾") || content.contains("垃圾")) {
            body = "您反映的垃圾清运问题已联系村保洁队尽快安排清运并加装巡查频次，确保周边环境整洁。";
        } else {
            body = "您反映的情况网格员已收到并登记，我们将在 1 个工作日内安排人员现场核查跟进，办理结果会第一时间在小程序更新。";
        }
        return hello + "关于您提交的「" + title + "」" + where + "：" + body + "如有紧急情况请致电村党群服务中心 0432-64216888。";
    }

    private String buildFallbackBrief(long pending, long today, int completionRate, long aiAnswers,
                                      List<Map<String, Object>> openList, List<Map<String, Object>> topQs, boolean ko) {
        if (ko) {
            String issuePart = openList.isEmpty()
                    ? "현재 적체된 긴급 민원이 없어 전반적으로 안정적입니다."
                    : "현재 확인이 필요한 미완료 민원 " + openList.size() + "건이 접수되어 순차 처리 중입니다.";
            return "1. 오늘 현황: 미처리 민원 " + pending + "건(오늘 신규 " + today + "건), 누적 완료율 "
                    + completionRate + "%, AI 누적 상담 " + aiAnswers + "건입니다.\n"
                    + "2. 주요 이슈: " + issuePart + "\n"
                    + "3. 조치 제안: 미접수 민원을 우선 접수·답변하고, AI 빈출 질문은 홈 공지로 사전 안내해 창구 부담을 줄이세요.";
        }
        String focus = openList.isEmpty()
                ? "当前无积压待办诉求，整体运行平稳。"
                : "待办诉求集中在「" + str(openList.get(0).get("title")) + "」等 " + openList.size() + " 项事务。";
        String aiHot = topQs.isEmpty()
                ? ""
                : "村民 AI 高频咨询集中在「" + str(topQs.get(0).get("question")) + "」。";
        return "1. 今日态势：全村待处理诉求 " + pending + " 条（今日新增 " + today + " 条），累计办结率 "
                + completionRate + "%，AI 小贾累计服务村民 " + aiAnswers + " 人次。\n"
                + "2. 群众焦点：" + focus + aiHot + "\n"
                + "3. 治理建议：优先清零待受理诉求并同步反馈进度；对 AI 高频政策咨询可置顶首页通知条，减少村民重复跑腿。";
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static long num(Object o) {
        if (o instanceof Number n) return n.longValue();
        try {
            return o == null ? 0L : Long.parseLong(String.valueOf(o));
        } catch (Exception e) {
            return 0L;
        }
    }
}
