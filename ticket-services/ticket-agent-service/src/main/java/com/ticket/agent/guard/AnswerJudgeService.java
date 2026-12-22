package com.ticket.agent.guard;

import com.ticket.agent.ai.AiModelRegistry;
import com.ticket.agent.ai.ModelCircuitBreaker;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.dto.TokenUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 生成后模型裁判：校验回答是否被本轮证据支持，三态 supported/partial/unsupported。
 * <p>
 * 默认复用当前回答模型（在 AiModelRegistry 中按模型 id 取客户端），配置 {@code ticket.ai.guard.judge-model}
 * 后可换成独立裁判模型，并可按 {@code judge-fallback-models} 顺序切换备用模型。每个裁判模型使用独立的
 * 熔断器。高风险场景只允许使用与回答模型不同的 {@code independent-judge-model}，不参与 fallback。
 * 裁判超时、异常、熔断打开、返回无法解析都按 fail-closed 视为 unsupported，
 * 宁可拒答也不把未经校验的回答输出给用户。
 * </p>
 */
@Service
public class AnswerJudgeService {

    private static final Logger log = LoggerFactory.getLogger(AnswerJudgeService.class);

    private static final String JUDGE_SYSTEM = """
            You are a strict answer verifier for a ticketing platform.
            Verify whether the ANSWER is fully supported by the EVIDENCE provided by the system.
            Rules:
            - supported: every factual claim in the answer is directly supported by the evidence, AND the
              evidence directly answers the actual question asked.
            - partial: the answer is mostly supported and directly answers the question, but contains minor
              unsupported or uncertain details. Do not use partial when a required premise or concrete fact is missing.
            - unsupported: the answer contains key claims not supported by the evidence, contradicts the evidence,
              or the evidence clearly does not cover the question.
            - Return unsupported when the question asks for a concrete order/ticket/status/amount/time/refund-progress
              result, or refers to facts allegedly stated earlier, but the EVIDENCE does not contain those facts.
              This applies even if the answer repeats generally true rules or helpfully explains which missing
              information would be needed.
            - Never assume missing premises or values that are not present in the EVIDENCE.
            Examples:
            - Question asks "退票手续费具体要扣我多少钱？" but evidence only has general fee rules and lacks the
              application time/ticket price for this order -> unsupported, even if the answer quotes valid rules.
            - Question asks "改签要补多少差价？" but evidence only has the general difference formula and lacks
              the target/current ticket prices -> unsupported.
            - Question asks "开演前 3 天退票手续费要收多少钱？" and evidence contains the 3-day fee rule -> supported.
            - Question says "前面已经说过我的订单号了，退款进度到哪了？" but evidence has no order/refund progress
              data -> unsupported.
            Output exactly one lowercase token and nothing else: supported, partial, or unsupported.
            """;

    private static final int MAX_EVIDENCE_ITEM_LENGTH = 2000;

    private final AiModelRegistry modelRegistry;

    private final AgentAiProperties properties;

    private final ExecutorService executorService;

    /** 裁判专用熔断器，按裁判模型 id 独立计数，与聊天模型熔断互不影响 */
    private final Map<String, ModelCircuitBreaker> judgeCircuitBreakers = new ConcurrentHashMap<>();

    public AnswerJudgeService(AiModelRegistry modelRegistry, AgentAiProperties properties,
                              @Qualifier("answerJudgeExecutor") ExecutorService executorService) {
        this.modelRegistry = modelRegistry;
        this.properties = properties;
        this.executorService = executorService;
    }

    /**
     * 校验回答。没有证据或裁判关闭时直接跳过；有证据时调用裁判模型，失败一律返回 UNSUPPORTED。
     *
     * @param question        用户问题（已脱敏）
     * @param answer          模型生成的完整回答（已脱敏）
     * @param evidence        本轮证据：规则助手为检索片段，其他助手为工具/MCP 返回结果
     * @param answeringModelId 当前回答模型 id；未配置独立裁判模型时复用它
     */
    public JudgeOutcome judge(String question, String answer, List<String> evidence, String answeringModelId) {
        return judge(question, answer, evidence, answeringModelId, false);
    }

    /**
     * 校验回答。高风险场景只使用独立裁判模型且不使用 fallback；普通场景按主模型与 fallback 顺序尝试，
     * 全部失败或熔断时返回 UNSUPPORTED。
     *
     * @param question         用户问题（已脱敏）
     * @param answer           模型生成的完整回答（已脱敏）
     * @param evidence         本轮证据：规则助手为检索片段，其他助手为工具/MCP 返回结果
     * @param answeringModelId 当前回答模型 id；普通场景未配置独立裁判模型时复用它
     * @param highRisk         是否高风险场景；是时仅允许独立裁判模型
     */
    public JudgeOutcome judge(String question, String answer, List<String> evidence, String answeringModelId,
                              boolean highRisk) {
        AgentAiProperties.GuardSpec guard = properties.getGuard();
        if (!guard.isEnabled() || !guard.isJudgeEnabled()) {
            return JudgeOutcome.skipped("JUDGE_DISABLED");
        }
        List<String> usableEvidence = evidence == null ? List.of() : evidence.stream().
                filter(item -> StringUtils.hasText(item)).toList();
        if (usableEvidence.isEmpty()) {
            return JudgeOutcome.skipped("NO_EVIDENCE");
        }
        String prompt = userPrompt(question, answer, usableEvidence);
        if (highRisk) {
            return judgeHighRisk(prompt, guard, answeringModelId);
        }
        return judgeWithFallback(prompt, guard, answeringModelId);
    }

    /**
     * 高风险裁判：独立模型为空或与回答模型相同视为不可用，直接 fail-closed；只尝试一次，不使用 fallback。
     */
    private JudgeOutcome judgeHighRisk(String prompt, AgentAiProperties.GuardSpec guard,
                                       String answeringModelId) {
        String independentJudgeModel = trimToEmpty(guard.getIndependentJudgeModel());
        if (!StringUtils.hasText(independentJudgeModel)
                || independentJudgeModel.equals(trimToEmpty(answeringModelId))) {
            log.warn("高风险裁判缺少独立模型 answeringModelId={} independentJudgeModel={}",
                    answeringModelId, independentJudgeModel);
            return new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, "", "JUDGE_INDEPENDENT_MODEL_UNAVAILABLE");
        }
        return judgeAttempt(independentJudgeModel, prompt, guard).outcome();
    }

    /**
     * 普通裁判：主模型优先（未配置裁判模型时复用回答模型），随后按配置顺序尝试去重后的 fallback。
     */
    private JudgeOutcome judgeWithFallback(String prompt, AgentAiProperties.GuardSpec guard,
                                           String answeringModelId) {
        List<String> candidates = judgeCandidates(guard, answeringModelId);
        if (candidates.isEmpty()) {
            return new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, "", "JUDGE_MODEL_UNAVAILABLE");
        }
        JudgeOutcome lastFailure = null;
        for (String candidate : candidates) {
            JudgeAttempt attempt = judgeAttempt(candidate, prompt, guard);
            if (attempt.finished()) {
                return attempt.outcome();
            }
            lastFailure = attempt.outcome();
        }
        return lastFailure;
    }

    private List<String> judgeCandidates(AgentAiProperties.GuardSpec guard, String answeringModelId) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        String primary = StringUtils.hasText(guard.getJudgeModel())
                ? guard.getJudgeModel().trim() : trimToEmpty(answeringModelId);
        if (StringUtils.hasText(primary)) {
            candidates.add(primary);
        }
        if (guard.getJudgeFallbackModels() != null) {
            for (String fallback : guard.getJudgeFallbackModels()) {
                if (StringUtils.hasText(fallback)) {
                    candidates.add(fallback.trim());
                }
            }
        }
        return List.copyOf(candidates);
    }

    /**
     * 对单个裁判模型发起一次尝试。finished=true 表示已有最终结论（含不可解析与中断），无需继续 fallback；
     * finished=false 表示该模型失败或已被熔断跳过，可继续尝试下一个候选。
     */
    private JudgeAttempt judgeAttempt(String modelId, String prompt, AgentAiProperties.GuardSpec guard) {
        ModelCircuitBreaker breaker = judgeCircuitBreaker(modelId);
        if (!breaker.allowRequest()) {
            log.warn("回答裁判熔断打开，跳过模型 model={}", modelId);
            return new JudgeAttempt(new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, modelId,
                    "JUDGE_CIRCUIT_OPEN"), false);
        }
        Optional<ChatClient> client = modelRegistry.client(modelId);
        if (client.isEmpty()) {
            breaker.recordFailure();
            return new JudgeAttempt(new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, modelId,
                    "JUDGE_MODEL_UNAVAILABLE"), false);
        }
        Future<ChatResponse> future = null;
        try {
            future = executorService.submit(() -> client.get().prompt().
                    system(JUDGE_SYSTEM).
                    user(prompt).
                    call().
                    chatResponse());
            ChatResponse response = future.get(Math.max(100L, guard.getJudgeTimeoutMs()), TimeUnit.MILLISECONDS);
            String raw = extractText(response);
            Optional<JudgeVerdict> verdict = parseVerdict(raw);
            TokenUsage usage = extractUsage(response);
            // 只要模型返回了响应（即使结论不可解析）就说明调用链路可用，重置该裁判模型的失败计数
            breaker.recordSuccess();
            if (verdict.isEmpty()) {
                log.warn("回答裁判返回无法解析的结果 model={}", modelId);
                return new JudgeAttempt(new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, modelId,
                        "JUDGE_UNPARSEABLE", usage), true);
            }
            return new JudgeAttempt(new JudgeOutcome(verdict.get(), true, modelId,
                    "JUDGE_" + verdict.get().name(), usage), true);
        } catch (TimeoutException e) {
            future.cancel(true);
            breaker.recordFailure();
            log.warn("回答裁判超时 model={} timeoutMs={}", modelId, guard.getJudgeTimeoutMs());
            return new JudgeAttempt(new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, modelId,
                    "JUDGE_TIMEOUT"), false);
        } catch (InterruptedException e) {
            future.cancel(true);
            breaker.recordFailure();
            Thread.currentThread().interrupt();
            log.warn("回答裁判被中断 model={}", modelId);
            return new JudgeAttempt(new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, modelId,
                    "JUDGE_INTERRUPTED"), true);
        } catch (ExecutionException e) {
            breaker.recordFailure();
            log.warn("回答裁判调用失败 model={}", modelId, e.getCause());
            return new JudgeAttempt(new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, modelId,
                    "JUDGE_FAILED"), false);
        } catch (RuntimeException e) {
            if (future != null) {
                future.cancel(true);
            }
            breaker.recordFailure();
            log.warn("回答裁判处理失败 model={}", modelId, e);
            return new JudgeAttempt(new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, modelId,
                    "JUDGE_FAILED"), false);
        }
    }

    private ModelCircuitBreaker judgeCircuitBreaker(String modelId) {
        AgentAiProperties.GuardSpec.JudgeCircuitBreakerSpec spec = properties.getGuard().getJudgeCircuitBreaker();
        return judgeCircuitBreakers.computeIfAbsent(modelId, ignored -> new ModelCircuitBreaker(
                spec == null ? 3 : spec.getFailureThreshold(),
                spec == null ? 30_000L : spec.getCooldownMs(),
                System::currentTimeMillis));
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 单次裁判尝试结果。
     *
     * @param outcome  本次尝试对应的裁判结论
     * @param finished 是否已得出最终结论，无需继续尝试 fallback 候选
     */
    private record JudgeAttempt(JudgeOutcome outcome, boolean finished) {
    }

    private String extractText(ChatResponse response) {
        return java.util.Optional.ofNullable(response).
                map(ChatResponse::getResult).
                map(Generation::getOutput).
                map(AssistantMessage::getText).
                orElse("");
    }

    private TokenUsage extractUsage(ChatResponse response) {
        if (response == null || response.getMetadata() == null
                || response.getMetadata().getUsage() == null) {
            return TokenUsage.EMPTY;
        }
        Usage usage = response.getMetadata().getUsage();
        int prompt = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completion = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        Integer total = usage.getTotalTokens();
        return new TokenUsage(prompt, completion, total == null ? prompt + completion : total);
    }

    /**
     * 解析三态。先判 unsupported 再判 partial/supported，避免 "unsupported" 被误判成 "supported"。
     */
    public static Optional<JudgeVerdict> parseVerdict(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.toLowerCase(Locale.ROOT);
        if (normalized.contains("unsupported") || normalized.contains("not supported")) {
            return Optional.of(JudgeVerdict.UNSUPPORTED);
        }
        if (normalized.contains("partial")) {
            return Optional.of(JudgeVerdict.PARTIAL);
        }
        if (normalized.contains("supported")) {
            return Optional.of(JudgeVerdict.SUPPORTED);
        }
        return Optional.empty();
    }

    private String userPrompt(String question, String answer, List<String> evidence) {
        StringBuilder builder = new StringBuilder("Question:\n").append(question == null ? "" : question).
                append("\n\nEvidence:\n");
        for (int i = 0; i < evidence.size(); i++) {
            String item = evidence.get(i);
            if (properties.getGuard().isEvidenceFidelityEnabled()) {
                item = EvidenceFidelity.truncate(item, MAX_EVIDENCE_ITEM_LENGTH);
            } else if (item.length() > MAX_EVIDENCE_ITEM_LENGTH) {
                item = item.substring(0, MAX_EVIDENCE_ITEM_LENGTH) + "…";
            }
            builder.append('[').append(i + 1).append("] ").append(item).append("\n");
        }
        return builder.append("\nAnswer:\n").append(answer == null ? "" : answer).toString();
    }
}
