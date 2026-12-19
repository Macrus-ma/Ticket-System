package com.ticket.notification.application.support;

import com.ticket.notification.domain.channel.DeliveryChannel;

import java.time.Duration;

/**
 * 渠道熔断打开时快速失败，dispatcher 据此保留 PENDING 且不消耗尝试次数。
 */
public class NotificationChannelCircuitOpenException extends RuntimeException {

    private final DeliveryChannel channel;

    private final Duration retryAfter;

    public NotificationChannelCircuitOpenException(DeliveryChannel channel, Duration retryAfter) {
        super("通知渠道 " + channel.name() + " 熔断中");
        this.channel = channel;
        this.retryAfter = retryAfter;
    }

    public DeliveryChannel channel() {
        return channel;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
