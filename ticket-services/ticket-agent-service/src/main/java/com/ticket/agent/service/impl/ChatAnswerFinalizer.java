package com.ticket.agent.service.impl;

import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.dto.TokenUsage;
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.enums.EvidenceCheckMode;
import com.ticket.agent.guard.AnswerJudgeService;
import com.ticket.agent.guard.EvidenceConsistencyChecker;
import com.ticket.agent.guard.JudgeOutcome;
import com.ticket.agent.guard.JudgeVerdict;
import com.ticket.agent.metrics.AiMetrics;
import com.ticket.agent.repository.ChatMessageRepository;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;

import static com.ticket.agent.service.impl.ChatContextPreparer.cost;
import static com.ticket.agent.service.impl.ChatContextPreparer.newMessage;

@Component
@RequiredArgsConstructor
class ChatAnswerFinalizer {

    private static final Logger log = LoggerFactory.getLogger(ChatAnswerFinalizer.class);

    private static final String EMPTY_ANSWER = "（模型没有返回内容，请换个问法再试）";

    private final ChatMessageRepository chatMessageRepository;

    private final AgentAiProperties agentAiProperties;

    private final AiTraceRecorder aiTraceRecorder;

    private final AiMetrics aiMetrics;

    private final AnswerJudgeService answerJudgeService;

    private final EvidenceConsistencyChecker evidenceConsistencyChecker;

    private final AiBudgetService aiBudgetService;

    private final AnswerCacheService answerCacheService;

    private final SessionSummaryService sessionSummaryService;

    private final ChatContextPreparer preparer;

    record ReviewedAnswer(String text, List<KnowledgeChunk> sources, TokenUsage usage,
                          boolean refused, String traceError) {
    }

    ReviewedAnswer review(AiCallContext callContext, String maskedMessage, String rawAnswer, String answer,
                          ChatResponse response, List<KnowledgeChunk> citationChunks, boolean ragGateAllowed) {
        if (answer.isBlank()) {
            answer = EMPTY_ANSWER;
        }
        TokenUsage usage = ChatResponseReader.mergeUsage(ChatResponseReader.extractUsage(response),
                callContext.accumulatedUsage());
        List<KnowledgeChunk> sources = citationChunks;
        boolean refused = false;
        String traceError = "";
        List<String> evidence = evidenceFor(callContext.type(), citationChunks, callContext);
        boolean guardEnabled = agentAiProperties.getGuard().isEnabled();
        EvidenceCheckMode checkMode = agentAiProperties.getGuard().getEvidenceCheckMode();
        boolean highRisk = callContext.hadToolExecution();
        if (callContext.type() == AssistantType.AGENT && !ragGateAllowed && callContext.toolEvidence().isEmpty()) {
            // 纯规则问答仍未过检索门槛：没有工具证据可救援时按 fail-closed 拒答。
            answer = agentAiProperties.getGuard().getRefusalReply();
            sources = List.of();
            refused = true;
            traceError = "RAG_EVIDENCE_AGENT_NO_TOOL";
        } else if (!evidence.isEmpty() && guardEnabled) {
            boolean deterministicViolation = false;
            if (checkMode != null && checkMode != EvidenceCheckMode.OFF) {
                EvidenceConsistencyChecker.CheckResult checkResult =
                        evidenceConsistencyChecker.check(callContext, answer, citationChunks);
                if (checkResult.status() == EvidenceConsistencyChecker.Status.VIOLATION) {
                    if (checkMode == EvidenceCheckMode.ENFORCE) {
                        deterministicViolation = true;
                        answer = agentAiProperties.getGuard().getRefusalReply();
                        sources = List.of();
                        refused = true;
                        traceError = checkResult.reason();
                        aiMetrics.answerGuard(callContext.type(), "deterministic", "refused");
                    } else {
                        log.warn("确定性证据检查命中（shadow 仅记录）type={} chatId={} reason={}",
                                callContext.type(), callContext.chatId(), checkResult.reason());
                        aiMetrics.answerGuard(callContext.type(), "deterministic", "violation-shadow");
                    }
                } else {
                    aiMetrics.answerGuard(callContext.type(), "deterministic",
                            checkResult.status() == EvidenceConsistencyChecker.Status.PASS ? "pass" : "skipped");
                }
            }
            if (!deterministicViolation) {
                if (checkMode == EvidenceCheckMode.SHADOW && highRisk) {
                    JudgeOutcome shadowOutcome = answerJudgeService.judge(maskedMessage,
                            rawAnswer.isBlank() ? answer : rawAnswer, evidence, callContext.modelId(), true);
                    usage = ChatResponseReader.mergeUsage(usage, shadowOutcome.usage());
                    aiMetrics.answerGuard(callContext.type(), "independent-judge",
                            "shadow-" + judgeMetricResult(shadowOutcome));
                    if (!shadowOutcome.judged() || shadowOutcome.verdict() != JudgeVerdict.SUPPORTED) {
                        log.info("高风险独立裁判影子结果 type={} chatId={} verdict={} reason={}",
                                callContext.type(), callContext.chatId(), shadowOutcome.verdict(), shadowOutcome.reason());
                    }
                }
                boolean useIndependent = checkMode == EvidenceCheckMode.ENFORCE && highRisk;
                JudgeOutcome outcome = useIndependent
                        ? answerJudgeService.judge(maskedMessage,
                                rawAnswer.isBlank() ? answer : rawAnswer, evidence, callContext.modelId(), true)
                        : answerJudgeService.judge(maskedMessage,
                                rawAnswer.isBlank() ? answer : rawAnswer, evidence, callContext.modelId());
                usage = ChatResponseReader.mergeUsage(usage, outcome.usage());
                aiMetrics.answerGuard(callContext.type(), useIndependent ? "independent-judge" : "judge",
                        judgeMetricResult(outcome));
                if (useIndependent && (!outcome.judged() || outcome.verdict() != JudgeVerdict.SUPPORTED)) {
                    answer = agentAiProperties.getGuard().getRefusalReply();
                    sources = List.of();
                    refused = true;
                    if (!outcome.judged()) {
                        traceError = outcome.reason();
                    } else if (outcome.verdict() == JudgeVerdict.PARTIAL) {
                        traceError = "JUDGE_HIGH_RISK_PARTIAL";
                    } else {
                        traceError = outcome.reason();
                    }
                } else if (outcome.judged() && !useIndependent && outcome.verdict() == JudgeVerdict.UNSUPPORTED) {
                    answer = agentAiProperties.getGuard().getRefusalReply();
                    sources = List.of();
                    refused = true;
                    traceError = outcome.reason();
                } else if (outcome.judged() && !useIndependent && outcome.verdict() == JudgeVerdict.PARTIAL) {
                    answer = answer + agentAiProperties.getGuard().getPartialNotice();
                }
            }
        }
        answer = SensitiveOutputFilter.sanitize(answer, refused);
        return new ReviewedAnswer(answer, sources, usage, refused, traceError);
    }

    String recordAnswer(AiCallContext context, ReviewedAnswer reviewed, long start, String cacheQuestion) {
        String text = CitationFormatter.appendSources(reviewed.text(), reviewed.sources());
        int tokens = reviewed.usage().totalTokens();
        chatMessageRepository.save(newMessage(context.chatId(), "assistant", text, tokens));
        refreshSummary(context.chatId());
        aiTraceRecorder.record(context.traceId(), context.chatId(), context.userId(), context.modelId(),
                context.type(), reviewed.usage(), cost(start), !reviewed.refused(), reviewed.traceError());
        aiMetrics.chatResult(reviewed.refused() ? "refused" : "success");
        aiMetrics.recordTokens(tokens);
        aiBudgetService.record(context.userId(), context.chatId(), tokens);
        if (cacheQuestion != null && !reviewed.refused()) {
            answerCacheService.put(cacheQuestion, context.modelId(), preparer.knowledgeVersionId(), text,
                    CitationFormatter.sources(reviewed.sources()));
        }
        return text;
    }

    private List<String> evidenceFor(AssistantType type, List<KnowledgeChunk> chunks, AiCallContext context) {
        if (type == AssistantType.RULE) {
            return chunks.stream().map(chunk -> "【" + chunk.title() + "】\n" + chunk.content()).toList();
        }
        if (type == AssistantType.AGENT) {
            List<String> evidence = new ArrayList<>();
            evidence.addAll(chunks.stream().
                    map(chunk -> "【规则：" + chunk.title() + "】\n" + chunk.content()).toList());
            evidence.addAll(context.toolEvidence());
            return List.copyOf(evidence);
        }
        return context.toolEvidence();
    }

    private String judgeMetricResult(JudgeOutcome outcome) {
        if (!outcome.judged()) {
            return "skipped";
        }
        return switch (outcome.verdict()) {
            case SUPPORTED -> "supported";
            case PARTIAL -> "partial";
            case UNSUPPORTED -> "JUDGE_UNSUPPORTED".equals(outcome.reason()) ? "refused" : "failed";
        };
    }

    void refreshSummary(String chatId) {
        try {
            sessionSummaryService.refresh(chatId);
        } catch (RuntimeException e) {
            log.warn("刷新会话摘要失败 conversationId={}", chatId, e);
        }
    }
}
