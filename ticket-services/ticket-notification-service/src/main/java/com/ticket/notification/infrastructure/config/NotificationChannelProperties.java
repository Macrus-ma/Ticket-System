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
}
