package com.ticket.ticket.infrastructure.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;

/**
 * 开启 Kafka 监听器注解处理；消费者参数由 spring.kafka.* 配置提供。
 */
@Configuration
@EnableKafka
public class TicketKafkaConfiguration {
}
