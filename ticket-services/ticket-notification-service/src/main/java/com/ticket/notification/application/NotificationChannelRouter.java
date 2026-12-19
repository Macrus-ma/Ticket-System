package com.ticket.notification.application;

import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * 按事件类型解析站外渠道。配置了事件级覆盖就用覆盖，否则使用默认渠道；
 * 站内信不走这里，始终必发。
 */
@Component
@RequiredArgsConstructor
public class NotificationChannelRouter {

    private final NotificationChannelProperties properties;

    public List<DeliveryChannel> channelsFor(NotificationEventType eventType) {
        List<DeliveryChannel> configured = properties.getEventChannels().get(eventType.name());
        List<DeliveryChannel> channels = configured == null ? properties.getDefaultChannels() : configured;
        if (channels == null) {
            return List.of();
        }
        return channels.stream().filter(Objects::nonNull).distinct().toList();
    }
}
