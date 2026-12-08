package com.ticket.order;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 订单服务启动类。
 * 扫描 com.ticket.common 以复用框架的错误处理、审计字段填充、Feign 透传等组件；
 * 开启定时任务用于超时关单扫描。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.order", "com.ticket.common"})
@EnableFeignClients(basePackages = "com.ticket.api")
@MapperScan("com.ticket.order.infrastructure.persistence.mapper")
@EnableScheduling
public class OrderServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
