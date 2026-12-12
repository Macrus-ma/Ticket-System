package com.ticket.admin.infrastructure.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * 监控中心基础装配：带超时的 RestClient，供聚合服务调用各实例 actuator。
 */
@Configuration
@EnableConfigurationProperties(AdminProperties.class)
public class AdminConfig {

    @Bean
    public RestClient actuatorRestClient(RestClient.Builder builder, AdminProperties properties) {
        // 连接/读取超时必须有：某个服务实例挂起时不能把监控中心线程一起拖住
        int timeoutMs = (int) Math.max(properties.getRequestTimeoutMs(), 500);
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMs);
        factory.setReadTimeout(timeoutMs);
        return builder.requestFactory(factory).build();
    }

    /** 暴露超时给调用方做日志/展示，避免魔数散落在各处 */
    public static Duration timeoutOf(AdminProperties properties) {
        return Duration.ofMillis(Math.max(properties.getRequestTimeoutMs(), 500));
    }
}
