package com.ticket.notification.support;

import com.ticket.notification.channel.DeliveryChannel;
import com.ticket.notification.channel.NotificationPermanentChannelException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 渠道调用保护：按渠道熔断并限制单次调用时长。
 * 熔断打开时不会调用渠道；超时/异常由 dispatcher 按普通失败计入重试，
 * 调用仍可能已在供应商侧完成，消费端以 deliveryId/eventId 作为幂等键。
 */
@Component
public class NotificationChannelSender implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(NotificationChannelSender.class);

    private final NotificationChannelResilienceSettings settings;

    private final CircuitBreakerRegistry circuitBreakerRegistry;

    private final TimeLimiter timeLimiter;

    private final ExecutorService executorService;

    public NotificationChannelSender(NotificationChannelResilienceSettings settings) {
        this.settings = settings;
        this.circuitBreakerRegistry = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom().
                failureRateThreshold(settings.failureRateThreshold()).
                slidingWindowSize(settings.slidingWindowSize()).
                minimumNumberOfCalls(settings.minimumNumberOfCalls()).
                waitDurationInOpenState(settings.waitDurationInOpenState()).
                permittedNumberOfCallsInHalfOpenState(settings.permittedNumberOfCallsInHalfOpenState()).
                build());
        this.timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom().
                timeoutDuration(settings.sendTimeout()).
                cancelRunningFuture(true).
                build());
        this.executorService = Executors.newVirtualThreadPerTaskExecutor();
    }

    public void send(DeliveryChannel channel, Runnable sendAction) {
        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker(channel.name());
        if (!breaker.tryAcquirePermission()) {
            throw new NotificationChannelCircuitOpenException(channel, settings.waitDurationInOpenState());
        }
        long startedAt = System.nanoTime();
        Future<Void> future;
        try {
            future = executorService.submit(() -> {
                sendAction.run();
                return null;
            });
        } catch (RuntimeException e) {
            breaker.releasePermission();
            throw e;
        }
        try {
            timeLimiter.executeFutureSupplier(() -> future);
            breaker.onSuccess(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            recordFailure(breaker, channel, startedAt, e);
            throw new IllegalStateException("通知渠道 " + channel + " 发送超时", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            recordFailure(breaker, channel, startedAt, e);
            throw new IllegalStateException("等待通知渠道 " + channel + " 发送被中断", e);
        } catch (Exception e) {
            future.cancel(true);
            Throwable cause = unwrap(e);
            if (cause instanceof NotificationPermanentChannelException permanent) {
                // 永久失败不是渠道健康度问题，释放刚申请的熔断许可且不计入失败计数
                breaker.releasePermission();
                throw permanent;
            }
            recordFailure(breaker, channel, startedAt, cause);
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("通知渠道 " + channel + " 发送失败", cause);
        }
    }

    private void recordFailure(CircuitBreaker breaker, DeliveryChannel channel, long startedAt, Throwable error) {
        breaker.onError(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS, error);
        log.debug("通知渠道调用失败 channel={}", channel, error);
    }

    private Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof ExecutionException || current instanceof CompletionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    @PreDestroy
    @Override
    public void close() {
        executorService.shutdownNow();
    }
}
