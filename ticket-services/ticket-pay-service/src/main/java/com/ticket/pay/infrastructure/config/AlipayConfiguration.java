package com.ticket.pay.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.pay.infrastructure.channel.alipay.AlipayClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 支付宝渠道配置装配。只有显式开启且密钥完整时才创建客户端；
 * 默认关闭保证本地与 Mock 演示启动不依赖任何支付宝配置。
 */
@Configuration
@EnableConfigurationProperties(AlipayProperties.class)
public class AlipayConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "ticket.pay.alipay", name = "enabled", havingValue = "true")
    public AlipayClient alipayClient(AlipayProperties properties, ObjectMapper objectMapper) {
        return new AlipayClient(properties, objectMapper);
    }
}
