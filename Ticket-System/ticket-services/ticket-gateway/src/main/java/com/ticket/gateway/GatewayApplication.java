package com.ticket.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * 统一网关：鉴权、链路追踪、限流、路由。
 * 只扫描网关自身与公共安全组件；禁止扫描 common-web（Servlet 组件与 WebFlux 冲突）。
 */
@EnableDiscoveryClient
@SpringBootApplication(scanBasePackages = {
        "com.ticket.gateway",
        "com.ticket.common.security"
})
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
