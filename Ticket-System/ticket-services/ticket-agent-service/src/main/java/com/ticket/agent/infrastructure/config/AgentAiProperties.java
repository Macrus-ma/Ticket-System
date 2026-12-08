package com.ticket.agent.infrastructure.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 助手自有配置。enabled 用于完全关闭模型调用（只保留 RAG 关键词降级），
 * maxHistoryMessages 控制每轮拼进 Prompt 的历史消息条数。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.ai")
public class AgentAiProperties {

    private boolean enabled = true;

    private int maxHistoryMessages = 10;
}
