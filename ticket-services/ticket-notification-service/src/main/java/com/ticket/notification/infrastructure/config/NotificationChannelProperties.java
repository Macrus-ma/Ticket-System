package com.ticket.notification.infrastructure.config;

import com.ticket.notification.domain.channel.DeliveryChannel;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 通知通道路由配置。默认所有事件同时投递邮件和短信，可用 event-channels 按事件类型缩小范围。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.notification.channels")
public class NotificationChannelProperties {

    private List<DeliveryChannel> defaultChannels = List.of(DeliveryChannel.EMAIL, DeliveryChannel.SMS);

    private Map<String, List<DeliveryChannel>> eventChannels = new LinkedHashMap<>();

    private Email email = new Email();

    /**
     * 邮件渠道的 provider 开关与发件人配置。mock 不连接任何 SMTP 服务；
     * smtp 需要同时配置 Spring Mail（spring.mail.*），并在启动时校验。
     */
    @Getter
    @Setter
    public static class Email {

        private Provider provider = Provider.MOCK;

        private String from = "no-reply@tickets.local";

        private String fromName = "Ticket System";

        public enum Provider {
            MOCK, SMTP
        }
    }
}
