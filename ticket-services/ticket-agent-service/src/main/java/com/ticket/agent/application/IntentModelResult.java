package com.ticket.agent.application;

/**
 * 模型返回的意图结构，仅用于 ChatClient.entity() 反序列化，不对外暴露。
 */
public record IntentModelResult(String intent, Double confidence) {
}
