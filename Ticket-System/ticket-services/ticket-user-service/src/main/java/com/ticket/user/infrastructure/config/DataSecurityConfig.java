package com.ticket.user.infrastructure.config;

import com.ticket.user.infrastructure.security.AesGcmCipher;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 加密组件装配。把配置解析与 Bean 生命周期分开，避免领域层直接依赖 Spring 配置类。
 */
@Configuration
@EnableConfigurationProperties(DataSecurityProperties.class)
public class DataSecurityConfig {

    @Bean
    public AesGcmCipher aesGcmCipher(DataSecurityProperties properties) {
        return AesGcmCipher.fromBase64(properties.getDataKey());
    }
}
