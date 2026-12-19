package com.ticket.trade;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 交易核心服务启动类：订单与票务合并为一个进程、一个逻辑数据源。
 * <p>
 * 下单准入、限购额度、订单、出票、按票退改与核销共用本地事务；program（库存/节目）与 pay（支付渠道）
 * 仍是远程服务，通过 ticket-api 的 Feign 契约调用。
 * </p>
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.order", "com.ticket.ticket", "com.ticket.trade", "com.ticket.common"})
@EnableScheduling
@EnableFeignClients(basePackages = "com.ticket.api")
@MapperScan({
        "com.ticket.order.infrastructure.persistence.mapper",
        "com.ticket.ticket.infrastructure.persistence.mapper",
        "com.ticket.trade.notification.infrastructure.persistence.mapper"
})
public class TradeServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(TradeServiceApplication.class, args);
    }
}
