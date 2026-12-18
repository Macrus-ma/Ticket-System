package com.ticket.ticket.domain.model;

import java.time.LocalDateTime;

/**
 * 实名限购额度占用记录，每张票一行。
 * 状态流转：HELD → CONFIRMED（出票成功）；HELD → RELEASED（取消/超时/补偿/过期）；
 * CONFIRMED → RELEASED（退票成功）。改签时同一行切换场次并同步迁移两个维度的计数。
 */
public record QuotaHolder(
        Long id,
        String orderNumber,
        Long ticketUserId,
        Long userId,
        Long programId,
        Long showTimeId,
        String holderName,
        Integer idType,
        String idLast4,
        String idHash,
        Integer state,
        LocalDateTime expireAt
) {

    public static final int STATE_HELD = 1;
    public static final int STATE_CONFIRMED = 2;
    public static final int STATE_RELEASED = 3;
}
