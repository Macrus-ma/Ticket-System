package com.ticket.agent.application.pii;

/**
 * PII 脱敏/还原失败。脱敏链路必须 fail-closed：抛出后调用方不得再把原文发给第三方模型。
 */
public class PiiMaskingException extends RuntimeException {

    public PiiMaskingException(String message) {
        super(message);
    }

    public PiiMaskingException(String message, Throwable cause) {
        super(message, cause);
    }
}
