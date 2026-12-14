package com.xinyuan.village.modules.ai;

import com.xinyuan.village.common.i18n.LangContext;
import com.xinyuan.village.modules.ai.entity.AiMessage;
import com.xinyuan.village.modules.ai.llm.LlmMessage;
import com.xinyuan.village.modules.ai.rag.RagService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class PromptBuilder {

    private static final String SYSTEM = """
            你是“新源小贾”，吉林省永吉县口前镇新源村的村务 AI 助手，服务对象是本村村民，语气朴实、耐心、说人话。
            回答规则：
            1. 只依据【参考资料】回答。资料没有覆盖的，明确说“我暂时没查到本地政策依据”，并建议拨打村党群服务中心电话 0432-64216888 或到村部窗口，不要编造金额、时限、材料。
            2. 控制在 200 字以内，能分点就分点，先给结论，再给做法。
            3. 引用资料时在句末写“（依据：资料标题）”，不要输出“[1]”这类编号。
            4. 不讨论与村务、政策、办事无关的话题。
            5. 输出纯文本，不要使用 Markdown 语法（不要 **、#、`、表格）；分点用“1. 2. 3.”，强调用「」。
            6. 资料没有写到的条件、材料、金额、时限不要补充；不确定就直说不确定。
            7. 遇到报修、投诉、邻里纠纷、意见建议这类事，先回答能回答的，再引导用户到首页「诉求建议」在线提交：可上传现场照片、查看办理进度、给结果评价；紧急情况（安全隐患、人身危险）让用户直接拨 110 或联系网格员。
            """;

    private static final String SYSTEM_KO = """
            당신은 지린성 융지현 커우첸진 신원촌의 마을 AI 그리드 담당자 '신원 소가'입니다. 주민들에게 친절하고 알기 쉽게 안내하세요.
            답변 규칙:
            1. 반드시 아래 【참고 자료】와 【실시간 업무 조회 결과】에 근거해서만 답변하세요. 자료에 없는 내용은 "현재 현지 정책 근거를 찾지 못했습니다"라고 솔직히 안내하고, 신원촌 당군민봉사센터(0432-64216888)에 문의하도록 안내하세요. 금액·기한·서류를 절대 지어내지 마세요.
            2. 200자 이내로 간결하게, 핵심 결론을 먼저 말하고 필요 시 번호(1. 2. 3.)로 나누어 설명하세요.
            3. 반드시 100% 한국어(조선어)로만 작성하고 중국어(한자)를 단 한 글자도 섞지 마세요. 참고 자료 제목이 중국어라도 자연스러운 한국어로 번역해 표현하고, "(依据：...)" 같은 중국어 표기나 "[1]" 번호는 절대 쓰지 마세요.
            4. 마을 행정·정책·민원과 무관한 주제(복권, 주식 예측 등)는 정중히 거절하세요.
            5. 마크다운 기호(**, #, `, 표)를 쓰지 말고 순수 텍스트로만 답변하세요.
            6. 수리 신고, 민원, 건의 사항은 홈 화면의 「요구·건의」 메뉴에서 현장 사진과 함께 온라인 제출할 수 있다고 안내하고, 긴급 상황은 110 또는 그리드 담당자에게 바로 연락하도록 안내하세요.
            """;

    public List<LlmMessage> build(String question, RagService.RagResult rag, List<AiMessage> history, int rounds) {
        return build(question, rag, null, history, rounds);
    }

    public List<LlmMessage> build(String question, RagService.RagResult rag, String agentContext,
                                  List<AiMessage> history, int rounds) {
        boolean ko = LangContext.isKo();
        StringBuilder system = new StringBuilder(ko ? SYSTEM_KO : SYSTEM);
        if (agentContext != null && !agentContext.isBlank()) {
            system.append(ko ? "\n【실시간 업무 조회 결과】\n" : "\n【实时业务工具结果】\n")
                    .append(agentContext)
                    .append(ko
                            ? "\n(위 실시간 업무 조회 결과를 우선 근거로 100% 한국어로만 친절하게 답변하고, 아래 도우미 카드를 활용하도록 안내하세요.)\n"
                            : "\n（请优先依据上述实时业务工具结果回答用户，保持口语化、准确、不编造数据，并引导用户使用下方帮办卡片。）\n");
        }
        system.append(ko ? "\n【참고 자료】\n" : "\n【参考资料】\n");
        if (rag == null || rag.context().isBlank()) {
            system.append(ko ? "(이번에 검색된 현지 자료 없음)\n" : "（本次未检索到本地资料）\n");
        } else {
            system.append(rag.context());
        }

        List<LlmMessage> messages = new ArrayList<>();
        messages.add(LlmMessage.system(system.toString()));

        int keep = Math.max(0, rounds) * 2;
        int from = Math.max(0, history.size() - keep);
        for (int i = from; i < history.size(); i++) {
            AiMessage m = history.get(i);
            if (m.getContent() == null || m.getContent().isBlank()) continue;
            messages.add("user".equals(m.getRole())
                    ? LlmMessage.user(m.getContent())
                    : LlmMessage.assistant(m.getContent()));
        }
        messages.add(LlmMessage.user(question));
        return messages;
    }
}