package com.ticket.api.program.dto;

import com.ticket.api.program.enums.SeatMode;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 扣减库存结果：返回服务端定价的座位快照（自动配座时可能与请求不同）与剩余库存。
 */
public record StockDeductResult(
        String orderNumber,
        Long categoryId,
        BigDecimal unitPrice,
        BigDecimal totalAmount,
        Integer remainStock,
        List<SeatDTO> seats,
        SeatMode seatMode,
        Long showTimeId,
        LocalDateTime showTime,
        String categoryName
) {
}
