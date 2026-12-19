package com.ticket.pay.infrastructure.channel.alipay;

/**
 * 支付宝协议/网络/验签失败。应用层可据此决定重试或失败；消息中不包含任何密钥。
 */
public class AlipayException extends RuntimeException {

    public AlipayException(String message) {
        super(message);
    }

    public AlipayException(String message, Throwable cause) {
        super(message, cause);
    }
}
