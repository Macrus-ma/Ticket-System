package com.ticket.agent.infrastructure.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 用户显式偏好存储配置。偏好只是可选的对话提示，按用户维度整键写入 KV，
 * 整键与单条偏好都按 preferenceTtlDays 过期，写入时刷新整键 TTL。
 */
@Data
@ConfigurationProperties(prefix = "ticket.ai.memory")
public class AgentMemoryProperties {

    private long preferenceTtlDays = 7L;

    private int maxPreferences = 20;

    private int maxPreferenceLength = 200;

    /** 会话摘要 TTL；摘要为确定性截断，不额外调用模型。 */
    private long summaryTtlHours = 24L;

    private int summaryMaxChars = 600;

    private int summaryRecentMessages = 6;
}
