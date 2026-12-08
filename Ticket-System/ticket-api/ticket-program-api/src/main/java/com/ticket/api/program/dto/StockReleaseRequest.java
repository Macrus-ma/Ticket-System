package com.ticket.api.program.dto;

/**
 * 释放库存请求（取消订单/超时关单/退款时调用）。
 */
public record StockReleaseRequest(
        Long programId,
        Long categoryId,
        Integer quantity,
        String orderNumber
) {
}
