package com.ticket.notification.application.support;

import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationChannel;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 通知渠道注册表。构造注入收集所有渠道实现，新增邮件/短信供应商不需要改应用服务分支。
 */
@Component
public class NotificationChannelRegistry {

    private final Map<DeliveryChannel, NotificationChannel> channels;

    public NotificationChannelRegistry(List<NotificationChannel> notificationChannels) {
        this.channels = notificationChannels.stream().
                collect(Collectors.toUnmodifiableMap(NotificationChannel::channel, Function.identity()));
    }

    public NotificationChannel resolve(DeliveryChannel channel) {
        NotificationChannel target = channels.get(channel);
        if (target == null) {
            throw new IllegalStateException("未配置通知渠道：" + channel);
        }
        return target;
    }
}
