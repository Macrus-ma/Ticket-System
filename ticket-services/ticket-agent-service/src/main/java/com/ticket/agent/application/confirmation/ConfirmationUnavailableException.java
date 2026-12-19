package com.ticket.agent.application.confirmation;

/**
 * 确认单存储/序列化不可用。写操作必须 fail-closed，不能退化为无确认执行。
 */
public class ConfirmationUnavailableException extends RuntimeException {

    public ConfirmationUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
