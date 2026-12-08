package com.ticket.agent.application;

/**
 * 一次模型调用的 token 用量。取不到时各字段为 0，落库仍写 0 而不是 null。
 */
public record TokenUsage(int promptTokens, int completionTokens, int totalTokens) {

    public static final TokenUsage EMPTY = new TokenUsage(0, 0, 0);
}
