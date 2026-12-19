package com.ticket.notification.application;

import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationChannelRouterTest {

    private final NotificationChannelProperties properties = new NotificationChannelProperties();
    private final NotificationChannelRouter router = new NotificationChannelRouter(properties);

    @Test
    @DisplayName("没有事件级覆盖时使用默认站外渠道")
    void usesDefaultChannels() {
        properties.setDefaultChannels(List.of(DeliveryChannel.EMAIL, DeliveryChannel.SMS));

        assertThat(router.channelsFor(NotificationEventType.TICKET_ISSUED))
                .containsExactly(DeliveryChannel.EMAIL, DeliveryChannel.SMS);
    }

    @Test
    @DisplayName("事件级配置覆盖默认渠道并去重")
    void eventOverrideWins() {
        properties.setDefaultChannels(List.of(DeliveryChannel.SMS));
        properties.setEventChannels(Map.of("TICKET_CHANGED",
                List.of(DeliveryChannel.EMAIL, DeliveryChannel.EMAIL)));

        assertThat(router.channelsFor(NotificationEventType.TICKET_CHANGED))
                .containsExactly(DeliveryChannel.EMAIL);
        assertThat(router.channelsFor(NotificationEventType.TICKET_REFUNDED))
                .containsExactly(DeliveryChannel.SMS);
    }
}
