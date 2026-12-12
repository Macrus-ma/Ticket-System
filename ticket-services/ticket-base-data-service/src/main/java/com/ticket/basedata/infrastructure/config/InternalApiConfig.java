package com.ticket.basedata.infrastructure.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 内部接口访问控制配置：只拦截 /internal/** 与 /channel/internal/**，公共接口不受影响。
 * <p>渠道内部查询按需求放在 /channel/internal/{code}，与 /internal/** 一样属于服务间接口，必须复用同一套令牌校验。</p>
 */
@Configuration
@EnableConfigurationProperties(InternalTokenProperties.class)
public class InternalApiConfig implements WebMvcConfigurer {

    private final InternalTokenProperties properties;

    public InternalApiConfig(InternalTokenProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new InternalTokenInterceptor(properties))
                .addPathPatterns("/internal/**", "/channel/internal/**");
    }
}
