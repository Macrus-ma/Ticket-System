package com.ticket.agent.guard;

import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.ToolObservation;
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.enums.AssistantType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceConsistencyCheckerTest {

    private static final KnowledgeChunk REFUND_CHUNK = new KnowledgeChunk(
            "退票时间与手续费", "开演前 7 天以上不收取手续费", "退票", "refund-rules.md");

    private static final KnowledgeChunk CHANGE_CHUNK = new KnowledgeChunk(
            "改签规则", "每张电子票仅可改签一次", "改签", "ticketing-rules.md");

    private static final List<KnowledgeChunk> CHUNKS = List.of(REFUND_CHUNK, CHANGE_CHUNK);

    private final EvidenceConsistencyChecker checker = new EvidenceConsistencyChecker();

    @Test
    @DisplayName("写工具失败却声称下单成功判为违规")
    void createOrderFailureWithSuccessClaimIsViolation() {
        AiCallContext context = contextWith(List.of(observation("createOrder", ToolObservation.Outcome.FAILURE)));

        EvidenceConsistencyChecker.CheckResult result = checker.check(context, "已为您下单成功，订单已创建。", CHUNKS);

        assertThat(result.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(result.reason()).isEqualTo("EVIDENCE_TOOL_FAILURE:createOrder");
    }

    @Test
    @DisplayName("写工具结果未知却声称退票成功判为违规")
    void refundUnknownWithSuccessClaimIsViolation() {
        AiCallContext context = contextWith(List.of(observation("refundTicket", ToolObservation.Outcome.UNKNOWN)));

        EvidenceConsistencyChecker.CheckResult result = checker.check(context, "退票申请已提交，请等待到账。", CHUNKS);

        assertThat(result.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(result.reason()).isEqualTo("EVIDENCE_TOOL_RESULT_UNKNOWN:refundTicket");
    }

    @Test
    @DisplayName("写工具失败却声称改签成功或已改签判为违规")
    void changeTicketFailureWithSuccessClaimIsViolation() {
        AiCallContext context = contextWith(List.of(observation("changeTicket", ToolObservation.Outcome.FAILURE)));

        assertThat(checker.check(context, "改签成功，请查看新票面。", CHUNKS).reason())
                .isEqualTo("EVIDENCE_TOOL_FAILURE:changeTicket");
        assertThat(checker.check(context, "您的票已改签到新场次。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
    }

    @Test
    @DisplayName("正常说明失败或结果未知且未声称成功时放行")
    void failureOrUnknownExplanationWithoutClaimPasses() {
        AiCallContext failure = contextWith(List.of(observation("createOrder", ToolObservation.Outcome.FAILURE)));
        EvidenceConsistencyChecker.CheckResult failureResult = checker.check(failure,
                "下单失败：所选票档库存不足，请更换票档后重试。", CHUNKS);
        assertThat(failureResult.status()).isEqualTo(EvidenceConsistencyChecker.Status.PASS);
        assertThat(failureResult.reason()).isEqualTo("PASS");

        AiCallContext unknown = contextWith(List.of(observation("refundTicket", ToolObservation.Outcome.UNKNOWN)));
        assertThat(checker.check(unknown, "退票结果暂未确认，请稍后查询订单状态。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
    }

    @Test
    @DisplayName("否定前缀后的成功字样不误判为成功声明")
    void negatedSuccessClaimsAreNotViolations() {
        AiCallContext context = contextWith(List.of(observation("createOrder", ToolObservation.Outcome.FAILURE)));

        for (String answer : List.of("未下单成功，请稍后重试。", "没有下单成功，库存不足。",
                "无法下单成功，请更换票档。", "并没有下单成功。")) {
            assertThat(checker.check(context, answer, CHUNKS).status()).as(answer)
                    .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
        }
    }

    @Test
    @DisplayName("否定片段之后另有肯定成功声明时仍判违规")
    void affirmedClaimAfterNegationIsViolation() {
        AiCallContext context = contextWith(List.of(observation("createOrder", ToolObservation.Outcome.FAILURE)));

        EvidenceConsistencyChecker.CheckResult result = checker.check(context, "未下单成功，但订单已创建。", CHUNKS);

        assertThat(result.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(result.reason()).isEqualTo("EVIDENCE_TOOL_FAILURE:createOrder");
    }

    @Test
    @DisplayName("工具成功或非写工具失败时不拦截成功措辞")
    void successfulOrReadToolOutcomeAllowsSuccessClaim() {
        AiCallContext success = contextWith(List.of(observation("createOrder", ToolObservation.Outcome.SUCCESS)));
        assertThat(checker.check(success, "下单成功，订单已创建。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);

        AiCallContext readFailure = contextWith(List.of(observation("queryOrder", ToolObservation.Outcome.FAILURE)));
        assertThat(checker.check(readFailure, "下单成功。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
    }

    @Test
    @DisplayName("片段编号越界判为未知引用")
    void segmentCitationOutOfRangeIsViolation() {
        EvidenceConsistencyChecker.CheckResult tooLarge = checker.check(null, "规则见【片段3】。", CHUNKS);
        assertThat(tooLarge.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(tooLarge.reason()).isEqualTo("EVIDENCE_CITATION_UNKNOWN");

        assertThat(checker.check(null, "规则见【片段0】。", CHUNKS).reason()).isEqualTo("EVIDENCE_CITATION_UNKNOWN");
    }

    @Test
    @DisplayName("片段带标题时必须与对应片段标题完全一致")
    void segmentCitationTitleMustMatch() {
        EvidenceConsistencyChecker.CheckResult mismatch = checker.check(null, "详见【片段1：改签规则】。", CHUNKS);
        assertThat(mismatch.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(mismatch.reason()).isEqualTo("EVIDENCE_CITATION_TITLE_MISMATCH");

        assertThat(checker.check(null, "详见【片段1：退票时间与手续费】与【片段2：改签规则】。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
        assertThat(checker.check(null, "详见【片段1】与【片段2】。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
        assertThat(checker.check(null, "详见【片段1： 退票时间与手续费 】。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
    }

    @Test
    @DisplayName("书名号引用必须匹配当前证据标题")
    void bracketTitleCitationMustMatchKnownTitle() {
        EvidenceConsistencyChecker.CheckResult mismatch = checker.check(null, "《退款到账时间》有明确规定。", CHUNKS);
        assertThat(mismatch.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(mismatch.reason()).isEqualTo("EVIDENCE_CITATION_TITLE_MISMATCH");

        assertThat(checker.check(null, "《退票时间与手续费》有明确规定。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
        assertThat(checker.check(null, "《 退票时间与手续费 》有明确规定。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
    }

    @Test
    @DisplayName("来源文件名引用必须匹配当前证据来源")
    void sourceFilenameCitationMustMatchKnownSource() {
        assertThat(checker.check(null, "依据 refund-rules.md 与 ticketing-rules.md 的规定。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);

        EvidenceConsistencyChecker.CheckResult mdUnknown = checker.check(null, "依据 unknown.md 的规定。", CHUNKS);
        assertThat(mdUnknown.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(mdUnknown.reason()).isEqualTo("EVIDENCE_CITATION_SOURCE_UNKNOWN");

        EvidenceConsistencyChecker.CheckResult pdfUnknown = checker.check(null, "详见 notes.pdf。", CHUNKS);
        assertThat(pdfUnknown.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(pdfUnknown.reason()).isEqualTo("EVIDENCE_CITATION_SOURCE_UNKNOWN");
    }

    @Test
    @DisplayName("URL 中的文件名片段与普通英文词不视为来源引用")
    void ignoresUrlFragmentsAndOrdinaryEnglishWords() {
        assertThat(checker.check(null, "可参考 https://example.com/docs/unknown.md 的说明。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
        assertThat(checker.check(null, "文件格式支持 .md 与 .pdf，详见 example.com。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
    }

    @Test
    @DisplayName("只有工具证据时引用检索片段、标题或来源同样判违规")
    void citationsAgainstToolEvidenceOnlyAreViolations() {
        AiCallContext context = toolEvidenceOnlyContext();

        assertThat(checker.check(context, "规则见【片段1】。", List.of()).reason())
                .isEqualTo("EVIDENCE_CITATION_UNKNOWN");
        assertThat(checker.check(context, "规则见《退票时间与手续费》。", List.of()).reason())
                .isEqualTo("EVIDENCE_CITATION_TITLE_MISMATCH");
        assertThat(checker.check(context, "规则见 refund-rules.md。", List.of()).reason())
                .isEqualTo("EVIDENCE_CITATION_SOURCE_UNKNOWN");
        assertThat(checker.check(context, "订单已支付。", List.of()).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
    }

    @Test
    @DisplayName("有证据但未出现显式引用时放行")
    void noCitationPassesWhenEvidenceExists() {
        assertThat(checker.check(null, "开演前 7 天以上退票不收取手续费。", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
    }

    @Test
    @DisplayName("没有本轮证据时返回不适用")
    void noEvidenceIsNotApplicable() {
        assertThat(checker.check(null, "任意回答", null).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.NOT_APPLICABLE);
        assertThat(checker.check(null, "任意回答", List.of()).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.NOT_APPLICABLE);

        AiCallContext context = new AiCallContext(1L, "chat-1", "trace-1", AssistantType.AGENT, "test-model", 3);
        context.observeToolsExecuted(List.of("createOrder"));
        context.observeToolObservations(List.of(observation("createOrder", ToolObservation.Outcome.FAILURE)));
        assertThat(checker.check(context, "下单成功", List.of()).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.NOT_APPLICABLE);
    }

    @Test
    @DisplayName("只有工具证据时仍检查写工具失败声明")
    void toolFailureCheckedWhenOnlyToolEvidenceExists() {
        AiCallContext context = contextWith(List.of(observation("createOrder", ToolObservation.Outcome.FAILURE)));

        EvidenceConsistencyChecker.CheckResult result = checker.check(context, "下单成功。", null);

        assertThat(result.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(result.reason()).isEqualTo("EVIDENCE_TOOL_FAILURE:createOrder");
    }

    @Test
    @DisplayName("同时存在工具失败声明和错误引用时优先返回工具失败违规")
    void toolViolationTakesPrecedenceOverCitationViolation() {
        AiCallContext context = contextWith(List.of(observation("createOrder", ToolObservation.Outcome.FAILURE)));

        EvidenceConsistencyChecker.CheckResult result = checker.check(context, "下单成功，详见【片段9】。", CHUNKS);

        assertThat(result.status()).isEqualTo(EvidenceConsistencyChecker.Status.VIOLATION);
        assertThat(result.reason()).isEqualTo("EVIDENCE_TOOL_FAILURE:createOrder");
    }

    @Test
    @DisplayName("空回答、空上下文、空片段安全处理")
    void handlesNullInputsSafely() {
        assertThat(checker.check(null, null, null).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.NOT_APPLICABLE);
        assertThat(checker.check(null, null, CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
        assertThat(checker.check(null, "   ", CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);

        AiCallContext context = contextWith(List.of(observation("createOrder", ToolObservation.Outcome.FAILURE)));
        assertThat(checker.check(context, null, CHUNKS).status())
                .isEqualTo(EvidenceConsistencyChecker.Status.PASS);
    }

    private AiCallContext contextWith(List<ToolObservation> observations) {
        AiCallContext context = new AiCallContext(1L, "chat-1", "trace-1", AssistantType.AGENT, "test-model", 3);
        context.observeToolsExecuted(List.of("writeTool"));
        context.observeToolEvidence(List.of("工具返回结果"));
        context.observeToolObservations(observations);
        return context;
    }

    private AiCallContext toolEvidenceOnlyContext() {
        AiCallContext context = new AiCallContext(1L, "chat-1", "trace-1", AssistantType.AGENT, "test-model", 3);
        context.observeToolsExecuted(List.of("getOrderDetail"));
        context.observeToolEvidence(List.of("订单 ORD-9001-001 状态：已支付"));
        return context;
    }

    private ToolObservation observation(String toolName, ToolObservation.Outcome outcome) {
        return new ToolObservation(toolName, outcome, "ORD-9001-001", "100.00", "TKT-9001-001");
    }
}
