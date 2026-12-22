package com.ticket.agent.service.impl;

import com.ticket.agent.ai.AiModelRegistry;
import com.ticket.agent.ai.AiModelStatus;
import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.ModelCircuitBreaker;
import com.ticket.agent.ai.ModelCircuitBreakerRegistry;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.confirmation.ConfirmationItem;
import com.ticket.agent.confirmation.ConfirmationMessage;
import com.ticket.agent.confirmation.ConfirmationRecord;
import com.ticket.agent.confirmation.ConfirmationStore;
import com.ticket.agent.confirmation.ConfirmationToolCall;
import com.ticket.agent.confirmation.ConfirmationUnavailableException;
import com.ticket.agent.dto.ChatRequest;
import com.ticket.agent.entity.ChatMessage;
import com.ticket.agent.entity.ChatSession;
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.enums.EvidenceCheckMode;
import com.ticket.agent.guard.AnswerJudgeService;
import com.ticket.agent.guard.EvidenceConsistencyChecker;
import com.ticket.agent.guard.EvidenceGate;
import com.ticket.agent.guard.JudgeOutcome;
import com.ticket.agent.guard.JudgeVerdict;
import com.ticket.agent.metrics.AiMetrics;
import com.ticket.agent.pii.PiiMaskingContext;
import com.ticket.agent.pii.PiiMaskingException;
import com.ticket.agent.rag.HybridRetriever;
import com.ticket.agent.rag.KnowledgeBase;
import com.ticket.agent.rag.KnowledgeVersionManager;
import com.ticket.agent.rag.RagResult;
import com.ticket.agent.repository.ChatMessageRepository;
import com.ticket.agent.repository.ChatSessionRepository;
import com.ticket.agent.service.UserPreferenceService;
import com.ticket.agent.tool.ToolAuditRecorder;
import com.ticket.agent.vo.ChatSyncResponse;
import com.ticket.agent.vo.PreferenceResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import reactor.core.publisher.Flux;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.mockito.ArgumentCaptor;

class ChatFlowTest {

    private final ChatSessionRepository chatSessionRepository = mock(ChatSessionRepository.class);
    private final ChatMessageRepository chatMessageRepository = mock(ChatMessageRepository.class);
    private final KnowledgeBase knowledgeBase = mock(KnowledgeBase.class);
    private final HybridRetriever hybridRetriever = mock(HybridRetriever.class);
    private final AiModelStatus aiModelStatus = mock(AiModelStatus.class);
    private final AiModelRegistry aiModelRegistry = mock(AiModelRegistry.class);
    private final AgentAiProperties agentAiProperties = new AgentAiProperties();
    private final AiTraceRecorder aiTraceRecorder = mock(AiTraceRecorder.class);
    private final GuardrailService guardrailService = mock(GuardrailService.class);
    private final QueryRewriter queryRewriter = mock(QueryRewriter.class);
    private final ModelCircuitBreakerRegistry modelCircuitBreakerRegistry = mock(ModelCircuitBreakerRegistry.class);
    private final AiMetrics aiMetrics = mock(AiMetrics.class);
    private final ChatToolFactory chatToolFactory = mock(ChatToolFactory.class);
    private final ChatConfirmationSupport chatConfirmationSupport = mock(ChatConfirmationSupport.class);
    private final ChatEventSender chatEventSender = mock(ChatEventSender.class);
    private final ToolAuditRecorder toolAuditRecorder = mock(ToolAuditRecorder.class);
    private final ExecutorService agentChatExecutor = mock(ExecutorService.class);
    private final ToolCallingManager toolCallingManager = mock(ToolCallingManager.class);
    private final ConfirmationStore confirmationStore = mock(ConfirmationStore.class);
    private final EvidenceGate evidenceGate = mock(EvidenceGate.class);
    private final AnswerJudgeService answerJudgeService = mock(AnswerJudgeService.class);
    private final EvidenceConsistencyChecker evidenceConsistencyChecker = mock(EvidenceConsistencyChecker.class);
    private final AiBudgetService aiBudgetService = mock(AiBudgetService.class);
    private final AiRateLimitService aiRateLimitService = mock(AiRateLimitService.class);
    private final AnswerCacheService answerCacheService = mock(AnswerCacheService.class);
    private final KnowledgeVersionManager knowledgeVersionManager = mock(KnowledgeVersionManager.class);
    private final UserPreferenceService userPreferenceService = mock(UserPreferenceService.class);
    private final SessionSummaryService sessionSummaryService = mock(SessionSummaryService.class);
    private final ToolHistoryService toolHistoryService = mock(ToolHistoryService.class);
    private final ChatClient client = mock(ChatClient.class);
    private final ChatClient.ChatClientRequestSpec prompt = mock(ChatClient.ChatClientRequestSpec.class, RETURNS_SELF);
    private final ModelCircuitBreaker breaker = mock(ModelCircuitBreaker.class);
    private final String question = "退票规则";
    private ChatSyncServiceImpl sync;
    private ChatStreamServiceImpl stream;
    private ChatConfirmationServiceImpl confirmation;
    private ChatAnswerFinalizer finalizer;

    @BeforeEach
    void setup() {
        var preparer = new ChatContextPreparer(
                chatSessionRepository, chatMessageRepository, knowledgeBase,
                hybridRetriever, aiModelStatus, aiModelRegistry,
                agentAiProperties, guardrailService, queryRewriter,
                aiMetrics, chatToolFactory, evidenceGate,
                aiBudgetService, knowledgeVersionManager, userPreferenceService,
                sessionSummaryService, toolHistoryService);
        finalizer = new ChatAnswerFinalizer(
                chatMessageRepository, agentAiProperties, aiTraceRecorder,
                aiMetrics, answerJudgeService, evidenceConsistencyChecker,
                aiBudgetService, answerCacheService, sessionSummaryService, preparer);
        sync = new ChatSyncServiceImpl(
                chatMessageRepository, knowledgeBase, aiModelStatus,
                aiModelRegistry, agentAiProperties, aiTraceRecorder,
                guardrailService, modelCircuitBreakerRegistry, aiMetrics,
                aiRateLimitService, answerCacheService, preparer,
                finalizer);
        stream = new ChatStreamServiceImpl(
                chatMessageRepository, knowledgeBase, aiModelStatus,
                aiModelRegistry, agentAiProperties, aiTraceRecorder,
                guardrailService, modelCircuitBreakerRegistry, aiMetrics,
                chatConfirmationSupport, chatEventSender, agentChatExecutor,
                confirmationStore, aiBudgetService, aiRateLimitService,
                answerCacheService, preparer, finalizer);
        confirmation = new ChatConfirmationServiceImpl(
                chatMessageRepository, aiModelStatus, aiModelRegistry,
                agentAiProperties, aiTraceRecorder, aiMetrics,
                chatToolFactory, chatConfirmationSupport, chatEventSender,
                toolAuditRecorder, agentChatExecutor, toolCallingManager,
                confirmationStore, finalizer);
        doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return null;
        }).when(agentChatExecutor).execute(any(Runnable.class));
        when(guardrailService.inspect(anyString())).thenReturn(new GuardrailService.Verdict(false, "", ""));
        when(aiRateLimitService.tryAcquire(1L)).thenReturn(true);
        when(aiBudgetService.check(eq(1L), any())).thenReturn(AiBudgetService.BudgetDecision.allowed());
        when(aiModelStatus.getModelName()).thenReturn("local");
        when(aiModelStatus.getNotConfiguredMessage()).thenReturn("未配置");
        when(aiModelRegistry.client("local")).thenReturn(Optional.of(client));
        when(aiModelRegistry.fallbackCandidates(any(), any())).thenReturn(List.of("local"));
        when(modelCircuitBreakerRegistry.breaker(any())).thenReturn(breaker);
        when(breaker.allowRequest()).thenReturn(true);
        when(chatToolFactory.callbacksFor(any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(new ToolCallback[0]);
        when(client.prompt()).thenReturn(prompt);
        when(prompt.call()).thenReturn(mock(ChatClient.CallResponseSpec.class));
        when(prompt.stream()).thenReturn(mock(ChatClient.StreamResponseSpec.class));
        when(prompt.call().chatResponse()).thenReturn(answer("回复"));
        when(prompt.stream().chatResponse()).thenReturn(Flux.just(answer("回复")));
        when(queryRewriter.rewrite(any(), any())).thenReturn(question);
        var chunk = new KnowledgeChunk("规则", "规则正文", "", "规则来源");
        when(hybridRetriever.retrieve(any())).thenReturn(new RagResult(RagResult.RagMode.KEYWORD,
                List.of(new RagResult.RetrievedChunk(chunk, 1, 1, 0, 0))));
        when(evidenceGate.evaluate(any())).thenReturn(new EvidenceGate.GateResult(true, "", 1, 1, 1, 0));
        when(knowledgeBase.formatOfflineAnswer(any(), any())).thenReturn("离线规则");
        when(answerJudgeService.judge(any(), any(), any(), any())).thenReturn(JudgeOutcome.skipped("offline"));
        when(evidenceConsistencyChecker.check(any(), any(), any())).thenReturn(
                new EvidenceConsistencyChecker.CheckResult(
                        EvidenceConsistencyChecker.Status.NOT_APPLICABLE, ""));
    }

    private ChatResponse answer(String text) {
        return ChatResponse.builder().generations(List.of(new Generation(new AssistantMessage(text)))).build();
    }

    private ChatSyncResponse sync(String type) {
        return sync.syncChat(new ChatRequest(type, null, question, null), 1L, "trace");
    }

    private void stream(String type) {
        var emitter = stream.streamChat(new ChatRequest(type, null, question, null), 1L, "trace");
        verify(chatEventSender).sendDone(eq(emitter), any(), eq("trace"));
    }

    @Test
    void syncAndStreamRecordOncePerTurn() {
        assertEquals("回复", sync("assistant").answer());
        stream("assistant");
        var events = inOrder(chatEventSender);
        events.verify(chatEventSender).sendMessage(any(), eq("回复"));
        events.verify(chatEventSender).sendDone(any(), any(), eq("trace"));
        verify(chatMessageRepository, times(4)).save(any());
        verify(aiBudgetService, times(2)).record(eq(1L), any(), anyInt());
    }

    @Test
    void guardAndLimiterShortCircuitBothPaths() {
        when(guardrailService.inspect(question)).thenReturn(new GuardrailService.Verdict(true, "rule", "阻止"));
        assertEquals("阻止", sync("assistant").answer());
        stream("assistant");
        when(guardrailService.inspect(question)).thenReturn(new GuardrailService.Verdict(false, "", ""));
        when(aiRateLimitService.tryAcquire(1L)).thenReturn(false);
        assertTrue(sync("assistant").answer().contains("频繁"));
        stream("assistant");
        verifyNoInteractions(client);
    }

    @Test
    void guardRefusalNeverPublishesOrCachesRawAnswer() {
        when(answerJudgeService.judge(any(), any(), any(), any())).
                thenReturn(new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, "judge", "JUDGE_UNSUPPORTED"));
        assertEquals(agentAiProperties.getGuard().getRefusalReply(), sync("rule").answer());
        stream("rule");
        verify(chatEventSender, never()).sendMessage(any(), eq("回复"));
        verify(answerCacheService, never()).put(any(), any(), any(), any(), any());
    }

    @Test
    void evidenceGateRejectsRuleAndAgentWithoutToolEvidence() {
        when(evidenceGate.evaluate(any())).thenReturn(new EvidenceGate.GateResult(false, "low", 0, 0, 0, 0));
        for (String type : List.of("rule", "agent")) {
            assertEquals(agentAiProperties.getGuard().getRefusalReply(), sync(type).answer());
            stream(type);
        }
        verify(client, times(2)).prompt();
    }

    @Test
    void noModelStillAllowsOfflineRules() {
        when(aiModelRegistry.client("local")).thenReturn(Optional.empty());
        assertTrue(sync("rule").answer().contains("离线规则"));
        stream("rule");
        assertThrows(BusinessException.class, () -> sync("assistant"));
        stream("assistant");
        verifyNoInteractions(client);
    }

    @Test
    void exhaustedBudgetUsesLocalEvidence() {
        when(aiBudgetService.check(eq(1L), any())).
                thenReturn(new AiBudgetService.BudgetDecision(true, true, 2, 2, 1, 1));
        assertTrue(sync("assistant").answer().contains("离线规则"));
        stream("rule");
        verifyNoInteractions(client);
    }

    @Test
    void cachedRuleBypassesModel() {
        when(answerCacheService.get(any(), any(), any())).
                thenReturn(Optional.of(new AnswerCacheService.CachedAnswer("缓存", List.of())));
        assertEquals("缓存", sync("rule").answer());
        stream("rule");
        verifyNoInteractions(client);
    }

    @Test
    void cachedRuleSkipsRetrievalBudgetAndProgress() {
        when(answerCacheService.get(any(), any(), any())).
                thenReturn(Optional.of(new AnswerCacheService.CachedAnswer("缓存", List.of())));

        assertEquals("缓存", sync("rule").answer());
        stream("rule");

        verify(hybridRetriever, never()).retrieve(any());
        verify(aiBudgetService, never()).check(any(), any());
        verify(chatEventSender, never()).sendProgress(any(), anyString(), anyString());
    }

    @Test
    void ruleStreamEmitsProgressBeforeAnswer() {
        stream("rule");

        var events = inOrder(chatEventSender);
        events.verify(chatEventSender).sendProgress(any(), eq("retrieval"), anyString());
        events.verify(chatEventSender).sendProgress(any(), eq("generation"), anyString());
        events.verify(chatEventSender).sendProgress(any(), eq("judgment"), anyString());
        events.verify(chatEventSender).sendMessage(any(), eq("回复"));
        events.verify(chatEventSender).sendDone(any(), any(), eq("trace"));
    }

    @Test
    void agentStreamUsesToolGenerationProgressStage() {
        stream("agent");

        verify(chatEventSender).sendProgress(any(), eq("retrieval"), anyString());
        verify(chatEventSender).sendProgress(any(), eq("tool_generation"), anyString());
        verify(chatEventSender).sendProgress(any(), eq("judgment"), anyString());
    }

    @Test
    void systemPromptIncludesHistoricalToolIndex() {
        when(toolHistoryService.formatIndex(eq(1L), any(), any(), eq(AssistantType.AGENT)))
                .thenReturn("- handle=h1 tool=getOrderDetail status=success summary=订单");

        sync("agent");

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(prompt).system(promptCaptor.capture());
        assertTrue(promptCaptor.getValue().contains("【历史工具结果索引】"));
        assertTrue(promptCaptor.getValue().contains("handle=h1"));
    }

    @Test
    void deterministicViolationRefusesBeforeJudgeInEnforceMode() {
        agentAiProperties.getGuard().setEvidenceCheckMode(EvidenceCheckMode.ENFORCE);
        when(evidenceConsistencyChecker.check(any(), any(), any())).thenReturn(
                EvidenceConsistencyChecker.CheckResult.violation("EVIDENCE_TOOL_FAILURE:createOrder"));

        assertEquals(agentAiProperties.getGuard().getRefusalReply(), sync("rule").answer());

        verify(answerJudgeService, never()).judge(any(), any(), any(), any());
    }

    @Test
    void deterministicViolationInShadowStillReturnsJudgeAnswer() {
        agentAiProperties.getGuard().setEvidenceCheckMode(EvidenceCheckMode.SHADOW);
        when(evidenceConsistencyChecker.check(any(), any(), any())).thenReturn(
                EvidenceConsistencyChecker.CheckResult.violation("EVIDENCE_TOOL_FAILURE:createOrder"));

        assertTrue(sync("rule").answer().contains("回复"));

        verify(answerJudgeService).judge(any(), any(), any(), any());
    }

    @Test
    void highRiskEnforceRequiresSupportedIndependentJudgeVerdict() {
        agentAiProperties.getGuard().setEvidenceCheckMode(EvidenceCheckMode.ENFORCE);
        when(evidenceConsistencyChecker.check(any(), any(), any())).thenReturn(
                EvidenceConsistencyChecker.CheckResult.pass());
        when(answerJudgeService.judge(any(), any(), any(), any(), eq(true))).thenReturn(
                new JudgeOutcome(JudgeVerdict.PARTIAL, true, "independent", "JUDGE_PARTIAL"));
        AiCallContext context = new AiCallContext(1L, "chat", "trace", AssistantType.AGENT, "local", 5);
        context.observeToolsExecuted(List.of("createOrder"));
        var chunk = new KnowledgeChunk("规则", "规则正文", "", "规则来源");

        var reviewed = finalizer.review(context, "问题", "回复", "回复",
                answer("回复"), List.of(chunk), true);

        assertTrue(reviewed.refused());
        assertEquals(agentAiProperties.getGuard().getRefusalReply(), reviewed.text());
        verify(answerJudgeService, never()).judge(any(), any(), any(), any());
    }

    @Test
    void openCircuitDegradesLocally() {
        when(breaker.allowRequest()).thenReturn(false);
        assertTrue(sync("assistant").answer().contains("熔断"));
        stream("assistant");
        verifyNoInteractions(client);
    }

    @Test
    void retriesOnlyBeforeAnyOutput() {
        when(aiModelRegistry.fallbackCandidates(any(), any())).thenReturn(List.of("local", "backup"));
        when(aiModelRegistry.client("backup")).thenReturn(Optional.of(client));
        var timeout = new RuntimeException("timeout");
        when(prompt.call().chatResponse()).thenThrow(timeout).thenReturn(answer("备用"));
        when(prompt.stream().chatResponse()).thenReturn(Flux.error(timeout)).thenReturn(Flux.just(answer("备用")));
        assertEquals("备用", sync("assistant").answer());
        stream("assistant");
        verify(chatEventSender).sendMessage(any(), eq("备用"));
        when(prompt.stream().chatResponse()).thenReturn(Flux.just(answer("首段")).concatWith(Flux.error(timeout)));
        stream("assistant");
        verify(aiModelRegistry, times(2)).client("backup");
    }

    @Test
    void terminalFailureIsRecordedWithoutRetry() {
        when(prompt.call().chatResponse()).thenThrow(new IllegalArgumentException("invalid"));
        when(prompt.stream().chatResponse()).thenReturn(Flux.error(new IllegalArgumentException("invalid")));
        assertThrows(BusinessException.class, () -> sync("assistant"));
        stream("assistant");
        verify(breaker, times(2)).recordReachable();
    }

    private ConfirmationRecord confirmation(long expires) {
        return new ConfirmationRecord("id", 1L, "chat", "trace", "agent", "local", "system",
                List.of(new ConfirmationMessage("user", "查询"), new ConfirmationMessage("assistant", "确认")),
                "购票", "", List.of(new ConfirmationToolCall("call", "function", "buy", "{}")),
                List.of(new ConfirmationItem("call", "call", "buy", "{}", null, null, null, List.of(),
                        null, null, null)), Map.of(), 1, 0L, expires);
    }

    @Test
    void cancelledRequestCannotBeReplayedOrConsumedByAnotherUser() {
        var record = confirmation(Long.MAX_VALUE);
        when(confirmationStore.find("id")).thenReturn(Optional.of(record));
        when(confirmationStore.take("id")).thenReturn(Optional.of(record)).thenReturn(Optional.empty());
        assertThrows(BusinessException.class, () -> confirmation.rejectConfirmation("id", 2L));
        verify(confirmationStore, never()).take(any());
        confirmation.rejectConfirmation("id", 1L);
        assertThrows(BusinessException.class, () -> confirmation.approveConfirmation("id", 1L, null));
        verify(chatMessageRepository, times(2)).save(any());
        verifyNoInteractions(toolCallingManager);
    }

    @Test
    void expiredAndMissingRequestsNeverRunTools() {
        assertThrows(BusinessException.class, () -> confirmation.rejectConfirmation("unknown", 1L));
        when(confirmationStore.find("id")).thenReturn(Optional.of(confirmation(1L)));
        assertThrows(BusinessException.class, () -> confirmation.approveConfirmation("id", 1L, "trace"));
        verify(confirmationStore).take("id");
        verifyNoInteractions(toolCallingManager);
    }

    @Test
    void approvalExecutesOnceAndResumesAnswer() {
        var record = confirmation(Long.MAX_VALUE);
        when(confirmationStore.find("id")).thenReturn(Optional.of(record));
        when(confirmationStore.take("id")).thenReturn(Optional.of(record)).thenReturn(Optional.empty());
        var result = mock(ToolExecutionResult.class);
        when(result.conversationHistory()).thenReturn(List.of(new UserMessage("购票")));
        when(toolCallingManager.executeToolCalls(any(), any(), any(ToolCallDecisions.class))).thenReturn(result);
        confirmation.approveConfirmation("id", 1L, null);
        assertThrows(BusinessException.class, () -> confirmation.approveConfirmation("id", 1L, null));
        verify(toolCallingManager).executeToolCalls(any(), any(), any(ToolCallDecisions.class));
        verify(chatEventSender).sendMessage(any(), eq("回复"));
        verify(chatEventSender).sendDone(any(), eq("chat"), eq("trace"));
    }

    @Test
    void ruleResponsesCacheOnlyFirstTurnAndPreservePartialNotice() {
        var active = mock(KnowledgeVersionManager.ActiveKnowledge.class);
        when(knowledgeVersionManager.current()).thenReturn(active);
        when(answerJudgeService.judge(any(), any(), any(), any())).
                thenReturn(new JudgeOutcome(JudgeVerdict.PARTIAL, true, "judge", "")).
                thenReturn(new JudgeOutcome(JudgeVerdict.SUPPORTED, true, "judge", ""));
        assertTrue(sync("rule").answer().contains(agentAiProperties.getGuard().getPartialNotice()));
        stream("rule");
        verify(answerCacheService, times(2)).put(eq(question), eq("local"), anyString(), any(), any());
        when(queryRewriter.rewrite(any(), any())).thenReturn("多轮退票问题");
        when(prompt.call().chatResponse()).thenReturn(answer(""));
        assertTrue(sync("rule").answer().contains("模型没有返回内容"));
        stream("rule");
        verify(answerCacheService, times(2)).get(any(), any(), any());
    }

    @Test
    void optionalMemoryFailureCannotBreakAnAnswer() {
        when(userPreferenceService.list(1L)).thenThrow(new IllegalStateException("unavailable"));
        when(sessionSummaryService.find(any())).thenThrow(new IllegalStateException("unavailable"));
        doThrow(new IllegalStateException("unavailable")).when(sessionSummaryService).refresh(any());
        when(aiBudgetService.check(eq(1L), any())).
                thenReturn(new AiBudgetService.BudgetDecision(false, true, 9, 0, 10, 10));
        assertEquals("回复", sync("assistant").answer());
        verify(aiMetrics).budgetEvent("token", "warning");
    }

    @ParameterizedTest
    @ValueSource(strings = {"下单", "购买", "买票", "购票", "改签", "退票", "退掉", "退款", "提交订单", "咨询"})
    void onlyExposeWriteToolsForExplicitIntent(String message) {
        agentAiProperties.getToolCalling().setAgentWriteEnabled(true);
        when(userPreferenceService.list(1L)).thenReturn(List.of(new PreferenceResponse("id", "偏好", null)));
        when(chatMessageRepository.listRecent(any(), anyInt())).thenReturn(history());
        when(chatToolFactory.callbacksFor(any(), any(), any(), any(), anyBoolean(), any())).
                thenReturn(new ToolCallback[]{mock(ToolCallback.class)});
        var session = new ChatSession(1L, "owned", 1L, "agent", "标题", null, null);
        when(chatSessionRepository.findByChatId("owned")).thenReturn(Optional.of(session));
        var result = sync.syncChat(new ChatRequest("agent", "owned", message, null), 1L, "trace");
        assertEquals("owned", result.chatId());
        verify(chatToolFactory).callbacksFor(any(), eq(1L), eq("owned"), any(), eq(!"咨询".equals(message)),
                any());
    }

    private List<ChatMessage> history() {
        return List.of(new ChatMessage(1L, "chat", "user", "提问", 0, null),
                new ChatMessage(2L, "chat", "assistant", "解答", 0, null),
                new ChatMessage(3L, "chat", "system", "系统", 0, null));
    }

    @Test
    void failedPreparationCompletesWithoutCallingModel() {
        var request = new ChatRequest("assistant", "missing", question, null);
        assertThrows(BusinessException.class, () -> sync.syncChat(request, 1L, "trace"));
        stream.streamChat(request, 1L, "trace");
        when(chatSessionRepository.findByChatId("missing")).thenThrow(new IllegalStateException("storage"));
        stream.streamChat(request, 1L, "trace");
        verify(chatEventSender, times(2)).sendDone(any(), eq(""), eq("trace"));
        verifyNoInteractions(client);
    }

    @Test
    void unavailableRetrievalStillExplainsBudgetLimit() {
        when(aiBudgetService.check(eq(1L), any())).
                thenReturn(new AiBudgetService.BudgetDecision(true, false, 0, 0, 0, 0));
        when(hybridRetriever.retrieve(any())).thenThrow(new IllegalStateException("offline"));
        assertEquals(agentAiProperties.getBudget().getExhaustedReply(), sync("assistant").answer());
    }

    @Test
    void ruleCircuitFallbackAndMissingCandidate() {
        when(aiModelRegistry.fallbackCandidates(any(), any())).thenReturn(List.of("missing", "local"));
        when(breaker.allowRequest()).thenReturn(false);
        assertTrue(sync("rule").answer().contains("离线规则"));
        stream("rule");
        verifyNoInteractions(client);
    }

    @Test
    void emptyResponseTriesNextCandidateThenFails() {
        when(aiModelRegistry.client("backup")).thenReturn(Optional.of(client));
        when(aiModelRegistry.fallbackCandidates(any(), any())).thenReturn(List.of("local", "backup"));
        when(prompt.call().chatResponse()).thenReturn(null);
        assertThrows(BusinessException.class, () -> sync("assistant"));
        verify(breaker, times(2)).recordFailure();
    }

    private ChatResponse paused() {
        var call = new AssistantMessage.ToolCall("id", "function", "buy", "{}");
        var assistant = AssistantMessage.builder().content("").toolCalls(List.of(call)).build();
        return ChatResponse.builder().
                metadata(ToolCallDecisions.AWAITING_DECISION_METADATA_KEY, ToolCallDecisions.toolCallKeys(assistant)).
                generations(List.of(new Generation(assistant))).build();
    }

    @Test
    void onlyStreamCanPersistApprovalRequest() {
        when(chatMessageRepository.listRecent(any(), anyInt())).thenReturn(history());
        when(prompt.call().chatResponse()).thenReturn(paused());
        assertTrue(sync("agent").answer().contains("确认"));
        verifyNoInteractions(confirmationStore);
        when(prompt.stream().chatResponse()).thenReturn(Flux.just(paused()));
        when(chatConfirmationSupport.buildConfirmationItem(any(), any(), any(), any())).
                thenReturn(confirmation(1L).items().getFirst());
        stream("agent");
        var order = inOrder(confirmationStore, chatEventSender);
        order.verify(confirmationStore).save(argThat(record -> record.history().size() == 2));
        order.verify(chatEventSender).sendConfirmationEvent(any(), any());
        order.verify(chatEventSender).sendDone(any(), any(), any());
        verifyNoInteractions(toolCallingManager);
    }

    @Test
    void failedPreviewOrUnavailableStoreNeverOffersWriteAction() {
        when(prompt.stream().chatResponse()).thenReturn(Flux.just(paused()));
        when(chatConfirmationSupport.buildConfirmationItem(any(), any(), any(), any())).
                thenThrow(new IllegalStateException("preview")).
                thenReturn(confirmation(1L).items().getFirst());
        stream("agent");
        verifyNoInteractions(confirmationStore);
        doThrow(new ConfirmationUnavailableException("store", null)).when(confirmationStore).save(any());
        stream("agent");
        verify(chatEventSender, never()).sendConfirmationEvent(any(), any());
        verifyNoInteractions(toolCallingManager);
    }

    @Test
    void storeFailureAndMissingModelFailClosed() {
        var failure = new ConfirmationUnavailableException("store", null);
        when(confirmationStore.find("id")).thenThrow(failure).thenReturn(Optional.of(confirmation(Long.MAX_VALUE)));
        when(confirmationStore.take("id")).thenThrow(failure).thenReturn(Optional.empty());
        assertThrows(BusinessException.class, () -> confirmation.rejectConfirmation("id", 1L));
        assertThrows(BusinessException.class, () -> confirmation.rejectConfirmation("id", 1L));
        when(aiModelRegistry.client("local")).thenReturn(Optional.empty());
        assertThrows(BusinessException.class, () -> confirmation.approveConfirmation("id", 1L, "trace"));
        verifyNoInteractions(toolCallingManager);
    }

    private void stubApproval(ConfirmationRecord record) {
        when(confirmationStore.find("id")).thenReturn(Optional.of(record));
        when(confirmationStore.take("id")).thenReturn(Optional.of(record));
        var result = mock(ToolExecutionResult.class);
        when(result.conversationHistory()).thenReturn(List.of(new UserMessage("购票")));
        when(toolCallingManager.executeToolCalls(any(), any(), any(ToolCallDecisions.class))).thenReturn(result);
    }

    @Test
    void invalidatedConfirmationTerminatesWithSafeMessage() {
        stubApproval(confirmation(Long.MAX_VALUE));
        doThrow(new BusinessException(ResultCode.PARAM_INVALID, "票价变化")).
                doThrow(new PiiMaskingException("privacy")).
                doThrow(new IllegalStateException("tools")).
                when(chatConfirmationSupport).revalidateApprovedWriteTools(any());
        for (int i = 0; i < 3; i++) {
            confirmation.approveConfirmation("id", 1L, "new");
        }
        verify(chatEventSender).sendMessage(any(), eq("票价变化"));
        verify(chatEventSender, times(3)).sendDone(any(), eq("chat"), eq("new"));
        verifyNoInteractions(toolCallingManager);
    }

    @Test
    void resumeSupportsLegacyHistoryAndPartialPlaceholder() {
        var old = confirmation(Long.MAX_VALUE);
        var legacy = new ConfirmationRecord("id", 1L, "chat", "trace", "agent", "local", null,
                null, "购票", null, null, old.items(), Map.of("__PII_PHONE_1__", "号码"), 1, 0, Long.MAX_VALUE);
        stubApproval(legacy);
        when(prompt.stream().chatResponse()).thenReturn(Flux.just(answer(""), answer("__PII_")));
        confirmation.approveConfirmation("id", 1L, " ");
        verify(chatEventSender).sendMessage(any(), eq("__PII_"));
        verify(chatEventSender).sendDone(any(), eq("chat"), eq("trace"));
    }

    @Test
    void resumeFailureIsTerminal() {
        stubApproval(confirmation(Long.MAX_VALUE));
        when(prompt.stream().chatResponse()).thenReturn(Flux.error(new RuntimeException("timeout")));
        confirmation.approveConfirmation("id", 1L, "new");
        verify(aiMetrics).chatResult("fail");
        verify(chatEventSender).sendDone(any(), eq("chat"), eq("new"));
    }

    @Test
    void privacyFailureBlocksAllModelCalls() {
        try (var ignored = mockConstruction(PiiMaskingContext.class, (masker, context) -> {
            when(masker.mask(any())).thenThrow(new PiiMaskingException("mask"));
        })) {
            assertThrows(BusinessException.class, () -> sync("assistant"));
            stream("assistant");
            verifyNoInteractions(client);
            verify(chatEventSender).sendMessage(any(), contains("隐私保护"));
        }
    }

    @Test
    void restorationFailureNeverDeliversRawText() {
        var restorer = mock(PiiMaskingContext.StreamingRestorer.class);
        when(restorer.append(any())).thenThrow(new PiiMaskingException("restore"));
        try (var ignored = mockConstruction(PiiMaskingContext.class, (masker, context) -> {
            when(masker.mask(any())).thenReturn("查询");
            when(masker.streamingRestorer()).thenReturn(restorer);
        })) {
            when(prompt.stream().chatResponse()).thenReturn(Flux.just(answer("敏感"), answer("文本")));
            stream("assistant");
            stubApproval(confirmation(Long.MAX_VALUE));
            confirmation.approveConfirmation("id", 1L, "trace");
            verify(chatEventSender, never()).sendMessage(any(), contains("敏感"));
            verify(aiMetrics, times(2)).chatResult("fail");
        }
    }

    @Test
    void incompleteToolPreviewTerminatesWithoutApproval() {
        var invalid = ChatResponse.builder().
                metadata(ToolCallDecisions.AWAITING_DECISION_METADATA_KEY, List.of("unknown")).
                generations(List.of(new Generation(new AssistantMessage("pending")))).build();
        when(prompt.stream().chatResponse()).thenReturn(Flux.just(invalid));
        stream("agent");
        verifyNoInteractions(confirmationStore, toolCallingManager);
        verify(chatEventSender).sendMessage(any(), contains("调用失败"));
    }

    @Test
    void missingFallbackAndPromptFailureAlwaysTerminate() {
        when(aiModelRegistry.fallbackCandidates(any(), any())).thenReturn(List.of("local", "missing"));
        when(prompt.stream().chatResponse()).thenReturn(Flux.error(new RuntimeException("timeout")));
        stream("assistant");
        when(client.prompt()).thenThrow(new IllegalStateException("prompt unavailable"));
        stream("assistant");
        verify(chatEventSender, times(2)).sendMessage(any(), contains("调用失败"));
        verify(breaker).recordFailure();
        verify(breaker).recordReachable();
    }

    @Test
    void failedPersistenceStillCompletesStream() {
        doThrow(new IllegalStateException("storage")).when(chatMessageRepository).
                save(argThat(message -> "assistant".equals(message.role())));
        stream("assistant");
        verify(chatEventSender).sendMessage(any(), eq("回复"));
        when(guardrailService.inspect(question)).thenReturn(new GuardrailService.Verdict(true, "rule", "阻止"));
        stream("assistant");
        verify(chatEventSender).sendMessage(any(), eq("阻止"));
    }
}
