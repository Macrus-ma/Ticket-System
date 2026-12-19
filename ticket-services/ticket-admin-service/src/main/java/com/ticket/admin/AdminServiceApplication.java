package com.ticket.admin;

import com.ticket.common.security.identity.ServiceIdentity;
import com.ticket.common.redis.lock.RedisLock;
import com.ticket.common.web.filter.TicketRequestContextFilter;
import com.ticket.common.web.handler.GlobalExceptionHandler;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Import;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 监控中心（自研轻量版）。
 * <p>
 * 不引入 Spring Boot Admin：当前技术栈是 Boot 4.1.3，第三方监控面板的版本矩阵对不上，
 * 引入后启动风险大于收益。这里直接基于 Eureka + actuator 做聚合：
 * 服务列表来自 Eureka，健康/指标来自各实例的 /actuator 端点，页面用内嵌静态 HTML。
 * </p>
 */
@EnableDiscoveryClient
@EnableScheduling
@Import({ServiceIdentity.class, TicketRequestContextFilter.class, RedisLock.class, GlobalExceptionHandler.class})
@SpringBootApplication(scanBasePackages = {"com.ticket.admin", "com.ticket.customize"})
@MapperScan("com.ticket.customize.infrastructure.persistence.mapper")
public class AdminServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdminServiceApplication.class, args);
    }
}
