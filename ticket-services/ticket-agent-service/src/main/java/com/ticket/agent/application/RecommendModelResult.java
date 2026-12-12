package com.ticket.agent.application;

/**
 * 模型返回的推荐条件结构，仅用于 ChatClient.entity() 反序列化，不对外暴露。
 */
public record RecommendModelResult(String keyword, String city, String category) {
}
