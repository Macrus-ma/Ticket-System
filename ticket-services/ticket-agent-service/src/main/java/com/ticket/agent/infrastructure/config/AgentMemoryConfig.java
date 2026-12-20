package com.ticket.agent.infrastructure.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 显式偏好配置装配。单独放置，避免和现有 AI 大配置互相影响。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AgentMemoryProperties.class)
public class AgentMemoryConfig {
}
