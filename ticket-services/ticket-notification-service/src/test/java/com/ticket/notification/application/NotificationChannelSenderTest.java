package com.ticket.notification.application;

import com.ticket.notification.application.support.NotificationChannelCircuitOpenException;
import com.ticket.notification.application.support.NotificationChannelResilienceSettings;
import com.ticket.notification.application.support.NotificationChannelSender;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationChannelSenderTest {

    @Test
    @DisplayName("渠道调用超过超时时间会被取消并按失败处理")
    void timesOutSlowChannel() {
        NotificationChannelSender sender = sender(Duration.ofMillis(50), 100f, 2, 2,
                Duration.ofSeconds(1), 1);
        try {
            assertThatThrownBy(() -> sender.send(DeliveryChannel.EMAIL, () -> sleep(300)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("超时");
        } finally {
            sender.close();
        }
    }

    @Test
    @DisplayName("连续失败达到阈值后熔断打开且不再调用渠道")
    void opensCircuitAfterFailures() {
        NotificationChannelSender sender = sender(Duration.ofSeconds(1), 50f, 2, 2,
                Duration.ofSeconds(5), 1);
        AtomicInteger invocations = new AtomicInteger();
        Runnable failing = () -> {
            invocations.incrementAndGet();
            throw new IllegalStateException("provider down");
        };
        try {
            assertThatThrownBy(() -> sender.send(DeliveryChannel.EMAIL, failing))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> sender.send(DeliveryChannel.EMAIL, failing))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> sender.send(DeliveryChannel.EMAIL, failing))
                    .isInstanceOf(NotificationChannelCircuitOpenException.class)
                    .satisfies(error -> assertThat(((NotificationChannelCircuitOpenException) error).retryAfter())
                            .isGreaterThan(Duration.ZERO));
            assertThat(invocations).hasValue(2);
        } finally {
            sender.close();
        }
    }

    @Test
    @DisplayName("永久失败释放熔断许可且不计入失败次数")
    void permanentFailureDoesNotOpenCircuit() {
        NotificationChannelSender sender = sender(Duration.ofSeconds(1), 50f, 2, 1,
                Duration.ofSeconds(5), 1);
        AtomicInteger invocations = new AtomicInteger();
        Runnable permanent = () -> {
            invocations.incrementAndGet();
            throw new NotificationPermanentChannelException("invalid address");
        };
        try {
            assertThatThrownBy(() -> sender.send(DeliveryChannel.EMAIL, permanent))
                    .isInstanceOf(NotificationPermanentChannelException.class);
            assertThatThrownBy(() -> sender.send(DeliveryChannel.EMAIL, permanent))
                    .isInstanceOf(NotificationPermanentChannelException.class);
            assertThat(invocations).hasValue(2);
        } finally {
            sender.close();
        }
    }

    private NotificationChannelSender sender(Duration timeout, float failureRate, int windowSize, int minimumCalls,
                                             Duration openWait, int halfOpenCalls) {
        return new NotificationChannelSender(new NotificationChannelResilienceSettings(
                timeout, failureRate, windowSize, minimumCalls, openWait, halfOpenCalls));
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
