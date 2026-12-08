package com.ticket.basedata.infrastructure.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 内部接口访问控制配置：只拦截 /internal/**，公共接口不受影响。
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
        registry.addInterceptor(new InternalTokenInterceptor(properties)).addPathPatterns("/internal/**");
    }
}
