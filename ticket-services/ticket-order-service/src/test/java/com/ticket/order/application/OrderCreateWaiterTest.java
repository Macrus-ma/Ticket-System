package com.ticket.order.application;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OrderCreateWaiterTest {

    private final OrderCreateWaiter waiter = new OrderCreateWaiter();

    @Test
    @DisplayName("已完成的下单信号立即可见，不会丢失")
    void alreadyCompletedSignalIsVisible() {
        OrderCreateWaiter.Waiter registration = waiter.register("order-1");

        waiter.complete("order-1");

        assertThat(waiter.await(registration, 1_000)).isTrue();
        waiter.close(registration);
    }

    @Test
    @DisplayName("等待方由异步完成信号唤醒而不是轮询数据库")
    void awaitWakesOnSignal() throws InterruptedException {
        OrderCreateWaiter.Waiter registration = waiter.register("order-2");
        Thread completer = new Thread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            waiter.complete("order-2");
        });
        completer.start();

        long startedAt = System.nanoTime();
        boolean signaled = waiter.await(registration, 2_000);
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;
        completer.join();
        waiter.close(registration);

        assertThat(signaled).isTrue();
        assertThat(elapsedMillis).isLessThan(1_000);
    }

    @Test
    @DisplayName("等待超时返回 false，留给调用方回查数据库")
    void timeoutReturnsFalse() {
        OrderCreateWaiter.Waiter registration = waiter.register("order-3");

        assertThat(waiter.await(registration, 30)).isFalse();
        waiter.close(registration);
        waiter.complete("order-3");
    }
}
