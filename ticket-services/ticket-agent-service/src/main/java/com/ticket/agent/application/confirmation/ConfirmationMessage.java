package com.ticket.agent.application.confirmation;

/**
 * 确认单中保存的会话消息（已脱敏）。用于用户确认后重建模型上下文续跑。
 */
public record ConfirmationMessage(String role, String content) {
}
