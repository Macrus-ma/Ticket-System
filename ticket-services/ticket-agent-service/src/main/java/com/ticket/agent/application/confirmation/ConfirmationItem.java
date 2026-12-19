package com.ticket.agent.application.confirmation;

import java.math.BigDecimal;
import java.util.List;

/**
 * 展示给用户确认的单个写操作摘要。createOrder 会带节目/票档/数量/购票人/金额；
 * 其他写工具暂时只展示工具名与参数。error 非空表示预校验失败，不应允许批准。
 */
public record ConfirmationItem(
        String toolCallKey,
        String toolCallId,
        String toolName,
        String arguments,
        String programTitle,
        String categoryName,
        Integer quantity,
        List<String> buyerNames,
        BigDecimal unitPrice,
        BigDecimal totalAmount,
        String error
) {

    public boolean ok() {
        return error == null || error.isBlank();
    }
}
