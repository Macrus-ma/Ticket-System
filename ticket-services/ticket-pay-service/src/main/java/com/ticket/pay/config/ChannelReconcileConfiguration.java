package com.ticket.pay.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(ChannelReconcileProperties.class)
public class ChannelReconcileConfiguration {
}
