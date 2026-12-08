package com.ticket.api.program.dto;

import java.math.BigDecimal;

/**
 * 座位快照。status：0 未售、1 锁定、2 已售；id 为 d_seat 主键，seatNo 是 Redis Hash 的 field。
 */
public record SeatDTO(
        Long id,
        String seatNo,
        Integer rowNo,
        Integer colNo,
        String area,
        BigDecimal price,
        Integer status
) {
}
