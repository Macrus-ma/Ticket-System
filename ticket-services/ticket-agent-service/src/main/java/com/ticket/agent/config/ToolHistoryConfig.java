package com.ticket.agent.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 工具历史独立配置；不修改现有 AI 大配置对象，避免与 embedding 配置改造互相影响。
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(ToolHistoryProperties.class)
public class ToolHistoryConfig {
}
