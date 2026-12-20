package com.ticket.agent.domain.model;

/**
 * 用户显式添加的对话偏好，按用户维度序列化为 JSON 列表存入 KV。
 * expiresAt 使用毫秒时间戳，避免依赖 KV 的 JSON 序列化器处理日期类型。
 */
public record UserPreference(
        String id,
        String content,
        long expiresAt
) {
}
