package com.ticket.program.domain.model;

import java.math.BigDecimal;

/**
 * 座位领域模型。status 取值为 {@link #UNSOLD}/{@link #LOCKED}/{@link #SOLD}，
 * 对应 Redis 的未售/锁定/已售三个 Hash。
 */
public record Seat(
        Long id,
        Long programId,
        Long categoryId,
        String seatNo,
        Integer rowNo,
        Integer colNo,
        String area,
        BigDecimal price,
        Integer status,
        String orderNumber,
        Long showTimeId
) {

    public static final int UNSOLD = 0;
    public static final int LOCKED = 1;
    public static final int SOLD = 2;

    /** Redis Hash 里的信息串：id|rowNo|colNo|area|price */
    public String toRedisInfo() {
        return id + "|" + rowNo + "|" + colNo + "|" + area + "|" + price;
    }

    public Seat withStatus(int newStatus, String newOrderNumber) {
        return new Seat(id, programId, categoryId, seatNo, rowNo, colNo, area, price, newStatus, newOrderNumber, showTimeId);
    }
}
