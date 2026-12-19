package com.ticket.agent.application;

/**
 * 需要轮换幂等键但共享存储不可用。此时不能生成新 token，否则重试会重复下单，因此 fail-closed。
 */
public class OrderIdempotencyUnavailableException extends RuntimeException {

    public OrderIdempotencyUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
