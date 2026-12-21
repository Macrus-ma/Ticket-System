package com.ticket.trade.config.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.trade.rule.ticket.IdNumberHasher;
import com.ticket.trade.rule.ticket.RiskRuleEngine;
import com.ticket.trade.rule.ticket.TicketQrSigner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 构造票务服务的密码学与规则引擎 Bean。IdNumberHasher 启动即校验密钥，
 * 避免密钥缺失时服务能启动、下单入口才在运行期报错。
 */
@Configuration
@EnableConfigurationProperties(TicketProperties.class)
public class TicketBeanConfiguration {

    @Bean
    public IdNumberHasher idNumberHasher(TicketProperties properties) {
        return new IdNumberHasher(properties.getIdHmacKey());
    }

    @Bean
    public RiskRuleEngine riskRuleEngine(ObjectMapper objectMapper) {
        return new RiskRuleEngine(objectMapper);
    }

    @Bean
    public TicketQrSigner ticketQrSigner(TicketProperties properties) {
        return new TicketQrSigner(properties.getQrSigningKey());
    }
}
