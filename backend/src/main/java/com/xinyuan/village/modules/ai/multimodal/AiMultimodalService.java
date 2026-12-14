package com.xinyuan.village.modules.ai.multimodal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xinyuan.village.common.enums.ErrorCode;
import com.xinyuan.village.common.exception.BizException;
import com.xinyuan.village.common.i18n.I18nService;
import com.xinyuan.village.common.i18n.LangContext;
import com.xinyuan.village.common.security.ContentSafetyService;
import com.xinyuan.village.config.AiProperties;
import com.xinyuan.village.modules.ai.llm.LlmClient;
import com.xinyuan.village.modules.ai.llm.LlmMessage;
import com.xinyuan.village.modules.ai.rag.RagService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/**
 * 模块四：多模态适老化能力（拍照识图填表 / 拍纸质通知大白话解读 / 语音转文字提问）。
 * 优先调用配置的视觉/语音模型；未配置或网络异常时优雅降级为「文本大模型 + 本地政策 RAG / 结构化辅助模板」，
 * 确保现场演示绝不白屏、不卡死、不报 500。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiMultimodalService {

    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_AUDIO_BYTES = 10 * 1024 * 1024;

    private final AiProperties props;
    private final LlmClient llmClient;
    private final RagService ragService;
    private final I18nService i18n;
    private final ContentSafetyService contentSafetyService;
    private final ObjectMapper mapper;

    @Value("${app.storage.base-dir:./data/upload}")
    private String uploadBaseDir;

    @Value("${app.storage.url-prefix:/static/upload}")
    private String uploadUrlPrefix;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public Map<String, Object> analyzeImage(String userId, String scene, String imageBase64,
                                            String fileUrl, String mimeType, String hint, String requestType) {
        boolean ko = LangContext.isKo();
        String safeScene = "request_fill".equalsIgnoreCase(trim(scene)) ? "request_fill" : "notice_read";
        String safeHint = trim(hint);
        if (!safeHint.isEmpty()) {
            contentSafetyService.assertSafe(safeHint, "ai_vision", userId);
        }
        String safeReqType = normalizeRequestType(requestType);
        String safeMime = normalizeMime(mimeType);

        byte[] imageBytes = resolveImageBytes(imageBase64, fileUrl);
        if (imageBytes == null && safeHint.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? "사진을 선택하거나 내용을 입력해 주세요" : "请先选择照片或填写补充说明");
        }
        if (imageBytes != null && imageBytes.length > MAX_IMAGE_BYTES) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? "사진 크기는 5MB 이하로 선택해 주세요" : "图片过大，请选择 5MB 以内的照片");
        }

        Map<String, Object> imageInfo = inspectImage(imageBytes);
        String cleanBase64 = imageBytes == null ? "" : Base64.getEncoder().encodeToString(imageBytes);

        if ("request_fill".equals(safeScene)) {
            return analyzeForRequestFill(ko, cleanBase64, safeMime, safeHint, safeReqType, imageInfo);
        }
        return analyzeForNoticeRead(ko, cleanBase64, safeMime, safeHint, imageInfo);
    }

    public Map<String, Object> transcribeAudio(String userId, MultipartFile file, String langParam, Long durationMs) {
        boolean ko = (langParam != null && !langParam.isBlank())
                ? langParam.trim().toLowerCase().startsWith("ko")
                : LangContext.isKo();
        String lang = ko ? "ko" : "zh";

        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? "녹음 파일이 비어 있습니다" : "录音文件为空，请重新按住说话");
        }
        if (file.getSize() > MAX_AUDIO_BYTES) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? "녹음 파일이 너무 큽니다(최대 10MB)" : "录音文件过大，请控制在 60 秒以内");
        }

        long safeDuration = durationMs == null ? 0L : Math.max(0L, durationMs);
        if (props.asrUsable()) {
            try {
                String text = callWhisperAsr(file, lang);
                if (text != null && !text.isBlank()) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("text", text.trim());
                    out.put("lang", lang);
                    out.put("mode", "asr");
                    out.put("needsManualConfirm", false);
                    out.put("durationMs", safeDuration);
                    out.put("message", ko ? "음성 인식이 완료되었습니다" : "语音识别成功");
                    return out;
                }
            } catch (Exception e) {
                log.warn("ASR transcription failed, falling back: {}", e.getMessage());
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", "");
        out.put("lang", lang);
        out.put("mode", "fallback");
        out.put("needsManualConfirm", true);
        out.put("durationMs", safeDuration);
        out.put("message", ko
                ? "클라우드 음성 인식 키가 아직 설정되지 않았습니다. 아래 자주 묻는 음성 질문을 누르거나 직접 수정해 바로 질문해 보세요."
                : "当前未配置云端语音转写密钥，可直接点选下方老人常用语音问句，或确认文字后发送给小贾。");
        out.put("quickPhrases", ko
                ? List.of(
                "올해 의료보험은 어떻게 납부하나요?",
                "내 민원과 요청 진행 상황 조회해 줘",
                "3조 26호 동쪽 가로등이 고장났는데 신고해 주세요",
                "우리 집 어르신 고령수당 신청할 수 있나요?")
                : List.of(
                "今年医保怎么缴，什么时候截止？",
                "查一下我的办件和诉求进度",
                "三组26号东侧路灯坏了三天，帮我报修一下",
                "看看我家老人能不能办高龄补贴"));
        return out;
    }

    private Map<String, Object> analyzeForRequestFill(boolean ko, String cleanBase64, String mimeType,
                                                      String hint, String reqType, Map<String, Object> imageInfo) {
        String mode = "assisted";
        String title = "";
        String content = "";
        String location = "";
        String suggestedType = reqType;
        String summary = "";

        if (props.visionUsable() && !cleanBase64.isEmpty()) {
            try {
                String prompt = ko
                        ? ("당신은 신원촌 마을 민원 접수 AI 도우미입니다. 첨부된 현장 사진을 보고 주민 대신 민원 신고서 초안을 작성하세요. "
                        + "반드시 한국어로만 작성하고 한자를 절대 쓰지 마세요. 순수 JSON 객체만 출력하세요(마크다운 금지):\n"
                        + "{\"title\":\"4~20자 핵심 제목\",\"content\":\"20~140자 현장 상황 설명 및 처리 요청\",\"location\":\"사진이나 설명에서 확인되는 위치(없으면 빈 문자열)\",\"suggestedType\":\"appeal|consult|suggestion\",\"summary\":\"한 줄 인식 요약\"}\n"
                        + (hint.isEmpty() ? "" : "주민 추가 설명: " + hint))
                        : ("你是新源村村务诉求受理 AI 助手。请识别这张现场照片并帮村民自动填写诉求表单。"
                        + "仅输出纯 JSON 对象（不要加 markdown 代码块）：\n"
                        + "{\"title\":\"4~20字简洁标题\",\"content\":\"20~150字具体情况描述与希望处理方式\",\"location\":\"从照片或说明中识别的地点（无法判断则留空）\",\"suggestedType\":\"appeal|consult|suggestion\",\"summary\":\"一句话识图结论\"}\n"
                        + (hint.isEmpty() ? "" : "村民补充说明：" + hint));
                String raw = callVisionChat(prompt, cleanBase64, mimeType);
                JsonNode node = parseJsonObject(raw);
                if (node != null) {
                    title = trim(node.path("title").asText(""));
                    content = trim(node.path("content").asText(""));
                    location = trim(node.path("location").asText(""));
                    suggestedType = normalizeRequestType(node.path("suggestedType").asText(reqType));
                    summary = trim(node.path("summary").asText(""));
                    if (title.length() >= 4 && content.length() >= 10) {
                        mode = "vision";
                    }
                }
            } catch (Exception e) {
                log.warn("Vision request_fill failed, fallback to assisted mode: {}", e.getMessage());
            }
        }

        if (!"vision".equals(mode) && props.usable()) {
            try {
                String sys = ko
                        ? "당신은 신원촌 마을 민원 자동 작성 도우미입니다. 반드시 한국어로만 답하고 한자를 쓰지 마세요. 순수 JSON만 출력하세요."
                        : "你是新源村村务诉求智能填表助手，语言朴实清晰，适合村里老人核对提交。仅输出纯 JSON。";
                String userPrompt = ko
                        ? ("주민이 현장 사진(" + describeImageBrief(imageInfo, true) + ")을 올리고 민원 유형 ["
                        + typeLabel(reqType, true) + "] 양식을 자동 입력하려고 합니다."
                        + (hint.isEmpty() ? " 아직 추가 설명은 입력하지 않았습니다." : " 추가 단서: " + hint)
                        + "\nJSON 형식: {\"title\":\"4~20자 제목\",\"content\":\"25~120자 구체적 설명(현장 사진 첨부 언급 포함)\",\"location\":\"단서에서 추출한 위치(없으면 빈 문자열)\",\"suggestedType\":\""
                        + reqType + "\",\"summary\":\"한 줄 요약\"}")
                        : ("村民上传了一张现场照片（" + describeImageBrief(imageInfo, false) + "），正在填写「"
                        + typeLabel(reqType, false) + "」表单。"
                        + (hint.isEmpty() ? "暂未填写文字补充。" : "已有文字线索：" + hint)
                        + "\n请生成便于老人核对修改的表单草稿，输出 JSON："
                        + "{\"title\":\"4~20字标题\",\"content\":\"25~130字具体情况描述（注明已附现场照片，便于网格员核查）\",\"location\":\"从线索提取的地点（无则留空）\",\"suggestedType\":\""
                        + reqType + "\",\"summary\":\"一句话摘要\"}");
                String raw = llmClient.chat(List.of(LlmMessage.system(sys), LlmMessage.user(userPrompt)));
                JsonNode node = parseJsonObject(raw);
                if (node != null) {
                    title = trim(node.path("title").asText(""));
                    content = trim(node.path("content").asText(""));
                    location = trim(node.path("location").asText(""));
                    summary = trim(node.path("summary").asText(""));
                }
            } catch (Exception e) {
                log.warn("Assisted LLM request_fill failed, using deterministic template: {}", e.getMessage());
            }
        }

        // 兜底保障：字段长度永远满足前端校验规则（title>=4, content>=10）
        if (title.length() < 4 || content.length() < 10) {
            Map<String, String> tpl = defaultRequestDraft(ko, reqType, hint);
            if (title.length() < 4) title = tpl.get("title");
            if (content.length() < 10) content = tpl.get("content");
            if (summary.isEmpty()) summary = tpl.get("summary");
        }
        if (title.length() > 40) title = title.substring(0, 40);
        if (content.length() > 280) content = content.substring(0, 280);
        if (location.length() > 50) location = location.substring(0, 50);

        List<Map<String, Object>> trace = List.of(
                traceStep(1,
                        ko ? "사진 수신 및 검증" : "图像采集与规格校验",
                        ko ? ("현장 사진 접수 완료(" + describeImageBrief(imageInfo, true) + ")")
                                : ("已接收现场照片（" + describeImageBrief(imageInfo, false) + "）")),
                traceStep(2,
                        ko ? ("vision".equals(mode) ? "시각 모델 현장 분석" : "사진 기반 초안 구성")
                                : ("vision".equals(mode) ? "多模态视觉模型识别" : "图文上下文草稿生成"),
                        "vision".equals(mode)
                                ? (ko ? "사진 속 문제 유형과 핵심 상황을 추출했습니다" : "已从现场照片提取问题类型与关键现象")
                                : (ko ? "민원 유형과 사진을 바탕으로 입력 초안을 생성했습니다" : "当前为辅助填表模式，已结合照片与表单类型生成标准草稿")),
                traceStep(3,
                        ko ? "양식 필드 자동 채우기" : "表单字段结构化回填",
                        ko ? "제목·구체적 상황 항목을 자동으로 채웠습니다. 확인 후 제출하세요"
                                : "已自动回填标题与具体情况，请核对位置细节后直接提交")
        );

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scene", "request_fill");
        out.put("mode", mode);
        out.put("title", title);
        out.put("content", content);
        out.put("location", location);
        out.put("suggestedType", suggestedType);
        out.put("summary", summary.isEmpty() ? title : summary);
        out.put("tip", "vision".equals(mode)
                ? (ko ? "AI 시각 모델이 현장 사진을 분석해 자동 입력했습니다. 확인 후 제출하세요."
                : "AI 视觉模型已识别现场照片并自动填表，请核对位置和细节后提交。")
                : (ko ? "현장 사진을 바탕으로 신고 초안을 자동 작성했습니다. 구체적인 위치와 상황을 확인·보완해 주세요."
                : "已结合现场照片为您生成诉求草稿，请核对并补充具体门牌位置后提交。"));
        out.put("imageInfo", imageInfo);
        out.put("trace", trace);
        return out;
    }

    private Map<String, Object> analyzeForNoticeRead(boolean ko, String cleanBase64, String mimeType,
                                                     String hint, Map<String, Object> imageInfo) {
        String mode = "assisted";
        String docType = "";
        String ocrText = "";
        String plainExplanation = "";
        List<String> keyPoints = new ArrayList<>();
        List<String> followUps = new ArrayList<>();
        boolean needRequestForm = false;

        if (props.visionUsable() && !cleanBase64.isEmpty()) {
            try {
                String prompt = ko
                        ? ("당신은 신원촌 어르신을 돕는 AI 그리드 담당자 '소가'입니다. 첨부된 종이 공지·증명서·안내문 사진을 읽고 어르신이 쉽게 이해할 수 있도록 쉬운 말로 설명하세요. "
                        + "반드시 한국어로만 작성하고 한자를 절대 쓰지 마세요. 순수 JSON 객체만 출력하세요:\n"
                        + "{\"docType\":\"문서 종류(예: 의료보험 납부 안내, 고령수당 안내서, 증명서)\",\"ocrText\":\"사진에서 읽은 핵심 문구 요약\",\"plainExplanation\":\"어르신께 친절하게 설명하는 2~4문장 쉬운 풀이\",\"keyPoints\":[\"핵심 요점1\",\"핵심 요점2\",\"핵심 요점3\"],\"followUps\":[\"이어서 물어볼 질문1\",\"이어서 물어볼 질문2\"],\"needRequestForm\":false}\n"
                        + (hint.isEmpty() ? "" : "주민 추가 질문: " + hint))
                        : ("你是新源村服务老年人的 AI 网格员“小贾”。请识别这张纸质通知、单据或证件照片，并用老年人一听就懂的大白话讲清楚。"
                        + "仅输出纯 JSON 对象（不要加 markdown 代码块）：\n"
                        + "{\"docType\":\"单据类型（如：医保缴费通知/高龄补贴告知书/证件材料/现场照片）\",\"ocrText\":\"从图片中识别到的核心文字摘要\",\"plainExplanation\":\"用亲切的大白话分 2~4 句讲清楚这张纸说的是什么、老人需要做什么\",\"keyPoints\":[\"要点1（时间/金额/条件）\",\"要点2（需要带什么材料）\",\"要点3（去哪办或找谁问）\"],\"followUps\":[\"推荐追问1\",\"推荐追问2\"],\"needRequestForm\":false}\n"
                        + (hint.isEmpty() ? "" : "村民补充提问：" + hint));
                String raw = callVisionChat(prompt, cleanBase64, mimeType);
                JsonNode node = parseJsonObject(raw);
                if (node != null) {
                    docType = trim(node.path("docType").asText(""));
                    ocrText = trim(node.path("ocrText").asText(""));
                    plainExplanation = trim(node.path("plainExplanation").asText(""));
                    keyPoints = readStringList(node.path("keyPoints"), 5);
                    followUps = readStringList(node.path("followUps"), 3);
                    needRequestForm = node.path("needRequestForm").asBoolean(false);
                    if (!plainExplanation.isEmpty()) {
                        mode = "vision";
                    }
                }
            } catch (Exception e) {
                log.warn("Vision notice_read failed, fallback to assisted mode: {}", e.getMessage());
            }
        }

        String ragQuery = buildRagQuery(ocrText, hint);
        RagService.RagResult rag = ragQuery.isEmpty() ? RagService.RagResult.empty() : ragService.retrieve(ragQuery);

        if (!"vision".equals(mode)) {
            if (props.usable()) {
                try {
                    String sys = ko
                            ? "당신은 신원촌 AI 그리드 담당자 '소가'입니다. 어르신이 종이 공지나 증명서 사진을 올렸을 때, 알기 쉬운 한국어로 친절하게 안내합니다. 한자를 절대 쓰지 말고 순수 JSON만 출력하세요."
                            : "你是新源村 AI 网格员“小贾”，擅长用大白话给村里老人讲解纸质通知、缴费单据和办事材料。仅输出纯 JSON。";
                    String userPrompt = ko
                            ? ("어르신이 사진(" + describeImageBrief(imageInfo, true) + ")을 올려 읽어 달라고 했습니다."
                            + (hint.isEmpty() ? " 추가 질문은 없습니다." : " 어르신 질문/유형: " + hint)
                            + (rag.context().isEmpty() ? "" : "\n참고할 신원촌 현지 정책 자료:\n" + rag.context())
                            + "\nJSON으로 출력하세요: {\"docType\":\"안내 유형\",\"plainExplanation\":\"친절하고 쉬운 설명 2~4문장(현재 클라우드 시각 모델 미설정으로 사진 속 작은 글자는 직접 판독하지 못했음을 부드럽게 안내하고, 정책 기준 핵심 절차를 알려줌)\",\"keyPoints\":[\"핵심 확인 사항1\",\"핵심 확인 사항2\",\"핵심 확인 사항3\"],\"followUps\":[\"추천 질문1\",\"추천 질문2\"],\"needRequestForm\":false}")
                            : ("村民拍了一张照片（" + describeImageBrief(imageInfo, false) + "）想让小贾帮忙看懂。"
                            + (hint.isEmpty() ? "暂未附文字说明。" : "村民选择的主题或提问：" + hint)
                            + (rag.context().isEmpty() ? "" : "\n本地村务政策参考：\n" + rag.context())
                            + "\n请输出纯 JSON：{\"docType\":\"纸质通知/材料类别\",\"plainExplanation\":\"亲切的大白话解读（2~4句；如实温和说明当前未接通云端OCR视觉密钥，已结合您选的主题和本村政策先为您讲清重点）\",\"keyPoints\":[\"关键要点1\",\"关键要点2\",\"关键要点3\"],\"followUps\":[\"继续追问1\",\"继续追问2\"],\"needRequestForm\":false}");
                    String raw = llmClient.chat(List.of(LlmMessage.system(sys), LlmMessage.user(userPrompt)));
                    JsonNode node = parseJsonObject(raw);
                    if (node != null) {
                        docType = trim(node.path("docType").asText(""));
                        plainExplanation = trim(node.path("plainExplanation").asText(""));
                        keyPoints = readStringList(node.path("keyPoints"), 5);
                        followUps = readStringList(node.path("followUps"), 3);
                        needRequestForm = node.path("needRequestForm").asBoolean(false);
                    }
                } catch (Exception e) {
                    log.warn("Assisted LLM notice_read failed, using deterministic fallback: {}", e.getMessage());
                }
            }
        }

        if (plainExplanation.isEmpty()) {
            docType = ko ? "종이 공지·서류 안내" : "纸质通知 / 办事单据解读";
            plainExplanation = ko
                    ? "사진을 잘 받았습니다. 현재 서버에 시각 OCR 키가 연결되어 있지 않아 사진 속 글자를 직접 읽을 수는 없지만, 공지 제목이나 궁금한 항목(의료보험·고령수당·서류 확인 등)을 말씀해 주시면 쉬운 말로 바로 설명해 드리고 음성으로도 읽어 드립니다."
                    : "照片已收到。当前环境暂未接入云端视觉 OCR 密钥，无法直接识读照片里的小字；您可以告诉我这张纸的主题（如医保缴费、高龄补贴、独生子女证或停水通知），或者直接拨打村党群服务中心电话 0432-64216888，我马上用大白话给您讲清楚并朗读出来。";
            keyPoints = ko
                    ? List.of(
                    "중요 기한·금액·제출 서류가 적힌 부분을 먼저 확인하세요",
                    "헷갈리는 글자나 절차가 있으면 사진 주제와 함께 질문해 주세요",
                    "직접 확인이 필요하면 마을 봉사센터(0432-64216888)로 전화하세요")
                    : List.of(
                    "重点看纸上的办理截止时间、缴费金额和所需证件",
                    "把不懂的那句话告诉我，小贾立即结合本村政策讲大白话",
                    "如需当面核对原件，可带到村党群服务中心或致电 0432-64216888");
        }
        if (followUps.isEmpty()) {
            followUps = ko
                    ? List.of("올해 의료보험은 어떻게 납부하나요?", "우리 집 어르신 고령수당 신청할 수 있나요?")
                    : List.of("今年医保怎么缴？", "看看我家老人能不能办高龄补贴");
        }

        StringBuilder answer = new StringBuilder();
        if (!docType.isEmpty()) {
            answer.append("【").append(docType).append("】\n");
        }
        answer.append(plainExplanation);
        if (!keyPoints.isEmpty()) {
            answer.append("\n\n").append(ko ? "핵심 요점:" : "重点提醒：");
            for (int i = 0; i < keyPoints.size(); i++) {
                answer.append("\n").append(i + 1).append(". ").append(keyPoints.get(i));
            }
        }

        boolean looksLikeRepair = needRequestForm
                || (safeHintOrOcr(hint, ocrText).matches(".*(路灯|报修|损坏|漏水|垃圾|积水|修一下|坑洼|가로등|고장|신고|수리|누수).*"));
        Map<String, Object> agentAction = null;
        if (looksLikeRepair) {
            agentAction = buildPhotoRepairAction(ko, hint, ocrText, plainExplanation);
        }

        List<Map<String, Object>> trace = List.of(
                traceStep(1,
                        ko ? "사진 업로드 및 화질 확인" : "图像采集与清晰度校验",
                        ko ? ("사진 수신 완료(" + describeImageBrief(imageInfo, true) + ")")
                                : ("已接收拍照文件（" + describeImageBrief(imageInfo, false) + "）")),
                traceStep(2,
                        ko ? ("vision".equals(mode) ? "시각 OCR 문자 인식" : "주제 분석 및 정책 검색")
                                : ("vision".equals(mode) ? "多模态视觉 OCR 识图" : "图文语义匹配与政策检索"),
                        "vision".equals(mode)
                                ? (ko ? "사진 속 문서 유형과 핵심 문구를 추출했습니다" : "已通过视觉模型识别图片内容与核心条目")
                                : (ko ? ("현지 마을 정책 " + rag.hitCount() + "건을 매칭했습니다")
                                : ("已检索本地村务政策库，命中 " + rag.hitCount() + " 条依据"))),
                traceStep(3,
                        ko ? "어르신 맞춤 쉬운 말 정리" : "适老化大白话解读输出",
                        ko ? "어르신이 듣기 쉬운 설명과 핵심 체크리스트를 생성했습니다"
                                : "已转换为通俗大白话要点，支持一键语音朗读")
        );

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scene", "notice_read");
        out.put("mode", mode);
        out.put("docType", docType);
        out.put("ocrText", ocrText);
        out.put("plainExplanation", plainExplanation);
        out.put("keyPoints", keyPoints);
        out.put("answer", answer.toString());
        List<Map<String, Object>> refs = rag.refs();
        localizeRefs(ko, refs);
        out.put("refs", refs);
        out.put("followUps", followUps);
        out.put("trace", trace);
        if (agentAction != null) out.put("agentAction", agentAction);
        out.put("tip", "vision".equals(mode)
                ? (ko ? "AI 시각 모델로 사진을 분석했습니다" : "已通过 AI 视觉模型识图解读")
                : (ko ? "정책 지식 기반 보조 해설 모드입니다(시각 모델 키 설정 시 자동 OCR 활성화)"
                : "当前为政策知识辅助解读模式（配置 AI_VISION_API_KEY 后自动启用真实识图 OCR）"));
        out.put("imageInfo", imageInfo);
        return out;
    }

    private Map<String, Object> buildPhotoRepairAction(boolean ko, String hint, String ocrText, String summary) {
        String title = hint.isEmpty()
                ? (ko ? "현장 사진 민원 신고" : "现场拍照问题报修")
                : (hint.length() > 24 ? hint.substring(0, 24) : hint);
        String content = !ocrText.isEmpty() ? ocrText : (!hint.isEmpty() ? hint : summary);
        if (content.length() < 10) {
            content = ko ? "현장 사진을 첨부하여 처리를 요청드립니다. 확인 부탁드립니다." : "已附现场照片反映问题，请网格员协助核查处理。";
        }
        Map<String, Object> prefill = new LinkedHashMap<>();
        prefill.put("kind", "request");
        prefill.put("requestType", "appeal");
        prefill.put("title", title);
        prefill.put("content", content.length() > 160 ? content.substring(0, 160) : content);
        prefill.put("location", "");
        prefill.put("contactPhone", "");

        Map<String, Object> act = new LinkedHashMap<>();
        act.put("type", "draft_request");
        act.put("badge", ko ? "AI 사진 대행" : "AI 识图帮办");
        act.put("title", ko ? "현장 신고서 초안을 준비했습니다" : "已为您整理现场报修草稿");
        act.put("fields", List.of(
                Map.of("label", ko ? "민원 제목" : "诉求标题", "value", title),
                Map.of("label", ko ? "상황 요약" : "情况摘要", "value", content.length() > 50 ? content.substring(0, 50) + "…" : content)
        ));
        act.put("buttonText", ko ? "바로 신고서 채우기" : "一键带入去报修");
        act.put("route", "/pages/request/appeal/index");
        act.put("prefill", prefill);
        return act;
    }

    private String callVisionChat(String prompt, String cleanBase64, String mimeType) throws Exception {
        AiProperties.Vision v = props.getVision();
        boolean useDedicated = v != null && v.isEnabled() && v.getApiKey() != null && !v.getApiKey().isBlank();
        String baseUrl = useDedicated ? v.getBaseUrl() : props.getBaseUrl();
        String apiKey = useDedicated ? v.getApiKey() : props.getApiKey();
        String model = useDedicated ? v.getModel() : props.getModel();
        int timeoutMs = useDedicated ? v.getTimeoutMs() : props.getTimeoutMs();

        ObjectNode root = mapper.createObjectNode();
        root.put("model", model);
        root.put("temperature", 0.2);
        root.put("max_tokens", 700);
        ArrayNode messages = root.putArray("messages");
        ObjectNode userMsg = messages.addObject();
        userMsg.put("role", "user");
        ArrayNode contentArr = userMsg.putArray("content");
        ObjectNode textPart = contentArr.addObject();
        textPart.put("type", "text");
        textPart.put("text", prompt);
        ObjectNode imgPart = contentArr.addObject();
        imgPart.put("type", "image_url");
        ObjectNode imgUrl = imgPart.putObject("image_url");
        imgUrl.put("url", "data:" + mimeType + ";base64," + cleanBase64);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl.replaceAll("/$", "") + "/chat/completions"))
                .timeout(Duration.ofMillis(Math.max(5000, timeoutMs)))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(root.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() >= 400) {
            throw new IllegalStateException("vision http " + resp.statusCode());
        }
        JsonNode json = mapper.readTree(resp.body());
        return json.path("choices").path(0).path("message").path("content").asText("");
    }

    private String callWhisperAsr(MultipartFile file, String lang) throws Exception {
        AiProperties.Asr asr = props.getAsr();
        String boundary = "----XinyuanAsr" + UUID.randomUUID().toString().replace("-", "");
        String fileName = file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()
                ? "voice.mp3" : file.getOriginalFilename().replaceAll("[\"\\r\\n]", "");
        String contentType = file.getContentType() == null || file.getContentType().isBlank()
                ? "audio/mpeg" : file.getContentType();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeFormField(out, boundary, "model", asr.getModel());
        writeFormField(out, boundary, "language", lang);
        writeFormField(out, boundary, "response_format", "json");
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(file.getBytes());
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(asr.getBaseUrl().replaceAll("/$", "") + "/audio/transcriptions"))
                .timeout(Duration.ofMillis(Math.max(5000, asr.getTimeoutMs())))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("Authorization", "Bearer " + asr.getApiKey())
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() >= 400) {
            throw new IllegalStateException("asr http " + resp.statusCode());
        }
        JsonNode json = mapper.readTree(resp.body());
        return json.path("text").asText("");
    }

    private void writeFormField(ByteArrayOutputStream out, String boundary, String name, String value) throws Exception {
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private byte[] resolveImageBytes(String imageBase64, String fileUrl) {
        String rawB64 = trim(imageBase64);
        if (!rawB64.isEmpty()) {
            int comma = rawB64.indexOf(',');
            if (rawB64.startsWith("data:") && comma > 0) {
                rawB64 = rawB64.substring(comma + 1);
            }
            try {
                return Base64.getDecoder().decode(rawB64.replaceAll("\\s+", ""));
            } catch (IllegalArgumentException e) {
                throw new BizException(ErrorCode.PARAM_INVALID, "图片数据格式不正确");
            }
        }
        String url = trim(fileUrl);
        if (!url.isEmpty()) {
            String prefix = uploadUrlPrefix.endsWith("/") ? uploadUrlPrefix : uploadUrlPrefix + "/";
            int idx = url.indexOf(prefix);
            if (idx >= 0) {
                String rel = url.substring(idx + prefix.length());
                if (!rel.isBlank() && !rel.contains("..")) {
                    try {
                        Path root = Path.of(uploadBaseDir).toAbsolutePath().normalize();
                        Path target = root.resolve(rel).normalize();
                        if (target.startsWith(root) && Files.isRegularFile(target)) {
                            long size = Files.size(target);
                            if (size <= MAX_IMAGE_BYTES) {
                                return Files.readAllBytes(target);
                            }
                        }
                    } catch (Exception e) {
                        log.warn("Read local uploaded image failed: {}", e.getMessage());
                    }
                }
            }
        }
        return null;
    }

    private Map<String, Object> inspectImage(byte[] bytes) {
        Map<String, Object> info = new LinkedHashMap<>();
        if (bytes == null || bytes.length == 0) {
            info.put("hasImage", false);
            return info;
        }
        info.put("hasImage", true);
        info.put("sizeKb", Math.max(1, Math.round(bytes.length / 1024.0)));
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img != null) {
                info.put("width", img.getWidth());
                info.put("height", img.getHeight());
                info.put("orientation", img.getWidth() >= img.getHeight() ? "landscape" : "portrait");
            }
        } catch (Exception ignored) {
        }
        return info;
    }

    private String describeImageBrief(Map<String, Object> info, boolean ko) {
        if (!Boolean.TRUE.equals(info.get("hasImage"))) {
            return ko ? "텍스트 단서" : "文字线索";
        }
        Object w = info.get("width");
        Object h = info.get("height");
        Object kb = info.get("sizeKb");
        if (w != null && h != null) {
            return w + "x" + h + ", " + kb + "KB";
        }
        return (kb == null ? "0" : kb) + "KB";
    }

    private Map<String, String> defaultRequestDraft(boolean ko, String reqType, String hint) {
        Map<String, String> m = new HashMap<>();
        if ("consult".equals(reqType)) {
            m.put("title", ko ? "사진 첨부 정책·업무 상담 요청" : "附图咨询村务政策办理");
            m.put("content", ko
                    ? (hint.isEmpty()
                    ? "관련 서류 및 현장 사진을 첨부하여 문의드립니다. 필요한 절차와 제출 서류를 안내해 주시기 바랍니다."
                    : hint + " (관련 사진을 첨부했습니다. 자세한 절차 안내 부탁드립니다.)")
                    : (hint.isEmpty()
                    ? "已上传相关材料/现场照片，想咨询这项事务具体怎么办理、还需要准备哪些证件，麻烦网格员帮忙解答。"
                    : hint + "（已附相关照片，请网格员协助核对并告知具体办理流程。）"));
            m.put("summary", ko ? "상담 요청 초안 생성 완료" : "已生成咨询帮办草稿");
        } else if ("suggestion".equals(reqType)) {
            m.put("title", ko ? "마을 환경·시설 개선 건의(사진 첨부)" : "附图反映村务环境改善建议");
            m.put("content", ko
                    ? (hint.isEmpty()
                    ? "현장 사진을 첨부하여 마을 환경 및 공공시설 개선 의견을 드립니다. 검토 후 반영해 주시면 감사하겠습니다."
                    : hint + " (현장 사진을 함께 올렸습니다. 개선 검토 부탁드립니다.)")
                    : (hint.isEmpty()
                    ? "已拍摄现场照片，建议村里对该处公共设施或村容环境进行优化完善，方便村民日常出行与生活。"
                    : hint + "（已附现场照片，希望村里结合实际情况予以改进。）"));
            m.put("summary", ko ? "건의 초안 생성 완료" : "已生成意见建议草稿");
        } else {
            m.put("title", ko ? "현장 사진 문제 신고 및 처리 요청" : "现场拍照设施问题报修反映");
            m.put("content", ko
                    ? (hint.isEmpty()
                    ? "현장 사진을 첨부하여 마을 내 시설 이상/생활 불편 사항을 신고합니다. 그리드 담당자 확인 후 신속히 처리해 주시기 바랍니다."
                    : hint + " (현장 사진을 첨부했습니다. 현장 확인 및 처리 부탁드립니다.)")
                    : (hint.isEmpty()
                    ? "已拍摄现场照片反映村内设施损坏或环境卫生问题，请村网格员核实具体位置并尽快安排人员处理。"
                    : hint + "（已附现场照片，请村网格员尽快核查并安排维修处理。）"));
            m.put("summary", ko ? "신고 초안 생성 완료" : "已生成现场报修诉求草稿");
        }
        return m;
    }

    private String buildRagQuery(String ocrText, String hint) {
        String raw = (trim(ocrText) + " " + trim(hint)).trim();
        if (raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw);
        if (raw.contains("의료보험") || raw.contains("보험")) sb.append(" 医保 缴费");
        if (raw.contains("고령") || raw.contains("수당") || raw.contains("어르신")) sb.append(" 高龄补贴 老人");
        if (raw.contains("양로") || raw.contains("연금")) sb.append(" 养老保险");
        if (raw.contains("외동")) sb.append(" 独生子女证");
        if (raw.contains("공지") || raw.contains("통지")) sb.append(" 村务通知 党群服务中心");
        return sb.toString();
    }

    private String safeHintOrOcr(String hint, String ocrText) {
        return (trim(hint) + " " + trim(ocrText)).toLowerCase();
    }

    private JsonNode parseJsonObject(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim();
        if (s.startsWith("```")) {
            s = s.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            s = s.substring(start, end + 1);
        }
        try {
            JsonNode n = mapper.readTree(s);
            return n.isObject() ? n : null;
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> readStringList(JsonNode arr, int max) {
        List<String> list = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode item : arr) {
                String v = trim(item.asText(""));
                if (!v.isEmpty()) list.add(v);
                if (list.size() >= max) break;
            }
        }
        return list;
    }

    private Map<String, Object> traceStep(int step, String title, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", step);
        m.put("title", title);
        m.put("detail", detail);
        return m;
    }

    private String normalizeRequestType(String type) {
        String t = trim(type).toLowerCase();
        if ("consult".equals(t) || "suggestion".equals(t) || "appeal".equals(t)) return t;
        return "appeal";
    }

    private String typeLabel(String type, boolean ko) {
        return switch (type) {
            case "consult" -> ko ? "상담·대행" : "咨询帮办";
            case "suggestion" -> ko ? "의견·건의" : "意见建议";
            default -> ko ? "요구·신고" : "诉求建议";
        };
    }

    private String normalizeMime(String mime) {
        String m = trim(mime).toLowerCase();
        if (m.equals("image/png") || m.equals("image/webp") || m.equals("image/jpeg") || m.equals("image/jpg")) {
            return m.equals("image/jpg") ? "image/jpeg" : m;
        }
        return "image/jpeg";
    }

    private void localizeRefs(boolean ko, List<Map<String, Object>> refs) {
        if (!ko || refs == null) return;
        for (Map<String, Object> r : refs) {
            if ("article".equals(String.valueOf(r.get("type"))) && r.get("articleId") != null) {
                i18n.attach(r, "article", String.valueOf(r.get("articleId")), "title");
            } else if ("item".equals(String.valueOf(r.get("type"))) && r.get("id") != null) {
                i18n.attach(r, "gov_item", String.valueOf(r.get("id")), "title");
            }
        }
    }

    private String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
