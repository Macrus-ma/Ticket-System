package com.ticket.agent.application.guard;

import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.application.TokenUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 生成后模型裁判：校验回答是否被本轮证据支持，三态 supported/partial/unsupported。
 * <p>
 * 默认复用当前回答模型（在 AiModelRegistry 中按模型 id 取客户端），配置 {@code ticket.ai.guard.judge-model}
 * 后可换成独立裁判模型。裁判超时、异常、返回无法解析都按 fail-closed 视为 unsupported，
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

    private final ExecutorService judgeExecutor;

    public AnswerJudgeService(AiModelRegistry modelRegistry, AgentAiProperties properties,
                              @Qualifier("answerJudgeExecutor") ExecutorService judgeExecutor) {
        this.modelRegistry = modelRegistry;
        this.properties = properties;
        this.judgeExecutor = judgeExecutor;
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
        AgentAiProperties.GuardSpec guard = properties.getGuard();
        if (!guard.isEnabled() || !guard.isJudgeEnabled()) {
            return JudgeOutcome.skipped("JUDGE_DISABLED");
        }
        List<String> usableEvidence = evidence == null ? List.of() : evidence.stream().
                filter(item -> StringUtils.hasText(item)).toList();
        if (usableEvidence.isEmpty()) {
            return JudgeOutcome.skipped("NO_EVIDENCE");
        }
        String judgeModelId = StringUtils.hasText(guard.getJudgeModel())
                ? guard.getJudgeModel().trim() : answeringModelId;
        Optional<ChatClient> client = modelRegistry.client(judgeModelId);
        if (client.isEmpty()) {
            return new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true,
                    StringUtils.hasText(judgeModelId) ? judgeModelId : "", "JUDGE_MODEL_UNAVAILABLE");
        }
        String prompt = userPrompt(question, answer, usableEvidence);
        Future<ChatResponse> future = judgeExecutor.submit(() -> client.get().prompt().
                system(JUDGE_SYSTEM).
                user(prompt).
                call().
                chatResponse());
        try {
            ChatResponse response = future.get(Math.max(100L, guard.getJudgeTimeoutMs()), TimeUnit.MILLISECONDS);
            String raw = extractText(response);
            Optional<JudgeVerdict> verdict = parseVerdict(raw);
            if (verdict.isEmpty()) {
                log.warn("回答裁判返回无法解析的结果 model={}", judgeModelId);
                return new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, judgeModelId, "JUDGE_UNPARSEABLE",
                        extractUsage(response));
            }
            return new JudgeOutcome(verdict.get(), true, judgeModelId, "JUDGE_" + verdict.get().name(),
                    extractUsage(response));
        } catch (TimeoutException e) {
            future.cancel(true);
            log.warn("回答裁判超时 model={} timeoutMs={}", judgeModelId, guard.getJudgeTimeoutMs());
            return new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, judgeModelId, "JUDGE_TIMEOUT");
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            log.warn("回答裁判被中断 model={}", judgeModelId);
            return new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, judgeModelId, "JUDGE_INTERRUPTED");
        } catch (ExecutionException e) {
            log.warn("回答裁判调用失败 model={}", judgeModelId, e.getCause());
            return new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, judgeModelId, "JUDGE_FAILED");
        } catch (RuntimeException e) {
            log.warn("回答裁判处理失败 model={}", judgeModelId, e);
            return new JudgeOutcome(JudgeVerdict.UNSUPPORTED, true, judgeModelId, "JUDGE_FAILED");
        }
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
            if (item.length() > MAX_EVIDENCE_ITEM_LENGTH) {
                item = item.substring(0, MAX_EVIDENCE_ITEM_LENGTH) + "…";
            }
            builder.append('[').append(i + 1).append("] ").append(item).append("\n");
        }
        return builder.append("\nAnswer:\n").append(answer == null ? "" : answer).toString();
    }
}
