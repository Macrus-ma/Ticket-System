package com.ticket.pay.domain.channel;

/**
 * 渠道日账单不可用（未生成/无明细/下载或解析失败）。对账服务据此降级为逐笔查单。
 */
public class ChannelBillUnavailableException extends RuntimeException {

    public ChannelBillUnavailableException(String message) {
        super(message);
    }

    public ChannelBillUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
