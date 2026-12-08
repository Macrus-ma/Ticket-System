package com.ticket.gateway.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 网关限流配置装配。
 * <p>网关只扫描 com.ticket.gateway 与 com.ticket.common.security，这里显式注册配置类。</p>
 */
@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfig {
}
