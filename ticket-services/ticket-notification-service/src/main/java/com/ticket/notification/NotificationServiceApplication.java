package com.ticket.notification;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 通知服务启动类。
 * <p>
 * 交易核心通过 RabbitMQ 发来业务结果事件，本服务负责幂等消费、落站内信、按通道投递。
 * 站内信与投递重试不依赖其他业务服务；SMTP 邮件投递时通过用户服务内部联系方式接口解析真实邮箱，
 * 需要 @EnableScheduling 驱动投递重试和管理端重放。
 * </p>
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.notification", "com.ticket.common"})
@EnableScheduling
@EnableRabbit
@EnableFeignClients(basePackages = "com.ticket.api")
@MapperScan("com.ticket.notification.infrastructure.persistence.mapper")
public class NotificationServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationServiceApplication.class, args);
    }
}
