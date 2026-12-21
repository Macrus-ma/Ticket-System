package com.ticket.agent.service.impl;

import com.ticket.agent.dto.TokenUsage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import java.util.Objects;
import java.util.Optional;

/** 同步和流式响应共用的文本解析与用量统计口径。 */
final class ChatResponseReader {

    private ChatResponseReader() {
    }

    static String extractText(ChatResponse response) {
        return Optional.ofNullable(response).
                map(ChatResponse::getResult).
                map(Generation::getOutput).
                map(AssistantMessage::getText).
                orElse("");
    }

    static boolean hasUsage(ChatResponse response) {
        return Optional.ofNullable(response).
                map(ChatResponse::getMetadata).
                map(metadata -> metadata.getUsage()).
                isPresent();
    }

    static TokenUsage extractUsage(ChatResponse response) {
        if (!hasUsage(response)) {
            return TokenUsage.EMPTY;
        }
        Usage usage = response.getMetadata().getUsage();
        int promptTokens = Objects.requireNonNullElse(usage.getPromptTokens(), 0);
        int completionTokens = Objects.requireNonNullElse(usage.getCompletionTokens(), 0);
        int totalTokens = Objects.requireNonNullElseGet(usage.getTotalTokens(), () -> promptTokens + completionTokens);
        return new TokenUsage(promptTokens, completionTokens, totalTokens);
    }

    static TokenUsage mergeUsage(TokenUsage left, TokenUsage right) {
        if (left == null) {
            return right == null ? TokenUsage.EMPTY : right;
        }
        if (right == null || right.totalTokens() == 0) {
            return left;
        }
        return new TokenUsage(left.promptTokens() + right.promptTokens(),
                left.completionTokens() + right.completionTokens(),
                left.totalTokens() + right.totalTokens());
    }
}
