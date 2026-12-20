package com.ticket.agent.application;

import com.ticket.agent.application.pii.PiiMaskingContext;
import com.ticket.agent.domain.model.AssistantType;

import java.util.List;
import java.util.Objects;

/**
 * 记忆注入拼接：偏好与会话摘要进入 system prompt 前必须经过与用户消息相同的 PII 脱敏上下文，
 * 避免上一轮聊天里的手机号/证件号绕开脱敏直达第三方模型；RULE 仍保持纯规则片段口径。
 */
public final class PromptMemoryEnricher {

    private PromptMemoryEnricher() {
    }

    public static String enrich(AssistantType type, String basePrompt, List<String> preferences,
                                String summary, PiiMaskingContext pii) {
        Objects.requireNonNull(pii, "PII 脱敏上下文不能为空");
        if (type == AssistantType.RULE) {
            return basePrompt;
        }
        StringBuilder enriched = new StringBuilder(basePrompt == null ? "" : basePrompt);
        if (preferences != null && !preferences.isEmpty()) {
            enriched.append("\n\n【用户显式偏好（仅用户主动填写，可按需遵循）】\n");
            for (String preference : preferences) {
                if (preference != null && !preference.isBlank()) {
                    enriched.append("- ").append(preference).append("\n");
                }
            }
        }
        if (summary != null && !summary.isBlank()) {
            enriched.append("\n\n【本会话此前摘要】\n").append(summary);
        }
        // 对整段 system prompt 脱敏，保证摘要/偏好与用户消息共享同一占位符上下文
        return pii.mask(enriched.toString());
    }
}
