package com.ticket.agent.application.confirmation;

/**
 * 暂停时模型生成的工具调用快照（arguments 中敏感字段保持占位符，执行前由工具回调还原）。
 */
public record ConfirmationToolCall(String id, String type, String name, String arguments) {
}
