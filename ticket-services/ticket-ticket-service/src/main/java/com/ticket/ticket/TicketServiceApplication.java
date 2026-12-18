package com.ticket.ticket;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 票务服务启动类：电子票签发、实名限购额度、风控、核销与退改签编排。
 * 依赖订单/支付/节目/用户服务的内部接口，因此需要开启 Feign 客户端扫描。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.ticket", "com.ticket.common"})
@EnableScheduling
@EnableFeignClients(basePackages = "com.ticket.api")
@MapperScan("com.ticket.ticket.infrastructure.persistence.mapper")
public class TicketServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(TicketServiceApplication.class, args);
    }
}
