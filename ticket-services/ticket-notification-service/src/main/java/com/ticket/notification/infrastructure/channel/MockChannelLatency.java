package com.ticket.notification.infrastructure.channel;

/**
 * Mock 渠道的可配置模拟延迟：默认 0，仅用于故障演练和容量基准模拟供应商耗时。
 */
final class MockChannelLatency {

    private MockChannelLatency() {
    }

    static void await(long latencyMs) {
        if (latencyMs <= 0) {
            return;
        }
        try {
            Thread.sleep(latencyMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("模拟通知渠道延迟被中断", e);
        }
    }
}
