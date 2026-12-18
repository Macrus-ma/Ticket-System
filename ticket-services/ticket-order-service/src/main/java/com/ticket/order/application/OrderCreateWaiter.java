package com.ticket.order.application;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 下单受理线程等待本机异步建单完成的内存信号，替代高频数据库轮询。
 * <p>
 * 只在同一个订单服务实例内生效；若消费者在其他实例落库，等待方超时后回查数据库并返回 pending，
 * 与原来的轮询语义一致，不依赖本地信号保证一致性。
 * </p>
 */
@Component
public class OrderCreateWaiter {

    private final ConcurrentHashMap<String, CompletableFuture<Void>> waiters = new ConcurrentHashMap<>();

    public Waiter register(String orderNumber) {
        CompletableFuture<Void> future = waiters.computeIfAbsent(orderNumber, key -> new CompletableFuture<>());
        return new Waiter(orderNumber, future);
    }

    public void complete(String orderNumber) {
        CompletableFuture<Void> waiter = waiters.remove(orderNumber);
        if (waiter != null) {
            waiter.complete(null);
        }
    }

    /**
     * @return 是否由完成信号唤醒；超时或被中断返回 false，调用方仍需回查数据库
     */
    public boolean await(Waiter waiter, long timeoutMillis) {
        try {
            waiter.future().get(Math.max(timeoutMillis, 0), TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            throw new IllegalStateException("等待订单创建信号失败", e);
        }
    }

    public void close(Waiter waiter) {
        waiters.remove(waiter.orderNumber(), waiter.future());
    }

    public record Waiter(String orderNumber, CompletableFuture<Void> future) {
    }
}
