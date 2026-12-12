package com.ticket.gateway.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 渠道签名配置装配。
 * <p>网关只扫描 com.ticket.gateway 与 com.ticket.common.security；配置类需要显式注册才能被绑定。</p>
 */
@Configuration
@EnableConfigurationProperties(ChannelSignatureProperties.class)
public class ChannelSignatureConfig {
}
