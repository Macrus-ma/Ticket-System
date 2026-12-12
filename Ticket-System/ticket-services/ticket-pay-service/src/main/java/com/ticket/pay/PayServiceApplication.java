package com.ticket.pay;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 支付服务启动类。
 * 依赖订单服务的内部接口回写订单状态，因此必须开启 Feign 客户端扫描。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.pay", "com.ticket.common"})
@EnableScheduling
@EnableFeignClients(basePackages = "com.ticket.api")
@MapperScan("com.ticket.pay.infrastructure.persistence.mapper")
public class PayServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(PayServiceApplication.class, args);
    }
}
