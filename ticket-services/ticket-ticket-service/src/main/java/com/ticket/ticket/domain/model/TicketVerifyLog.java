package com.ticket.ticket.domain.model;

import java.time.LocalDateTime;

/**
 * 核销/撤销审计记录。成功与失败都落库；撤销记录通过 relatedLogId 关联原核销记录。
 */
public record TicketVerifyLog(
        Long id,
        Long ticketId,
        String ticketCode,
        String orderNumber,
        Long operatorId,
        Integer action,
        String result,
        String failureCode,
        String reason,
        Long relatedLogId,
        String clientIp,
        LocalDateTime createTime
) {

    public static final int ACTION_VERIFY = 1;
    public static final int ACTION_REVOKE = 2;
    public static final String RESULT_SUCCESS = "SUCCESS";
    public static final String RESULT_REVERSED = "REVERSED";
    public static final String RESULT_ALREADY_USED = "ALREADY_USED";
    public static final String RESULT_ID_MISMATCH = "ID_MISMATCH";
    public static final String RESULT_OUT_OF_WINDOW = "OUT_OF_WINDOW";
    public static final String RESULT_NO_PERMISSION = "NO_PERMISSION";
    public static final String RESULT_NOT_FOUND = "NOT_FOUND";
    public static final String RESULT_INVALID_STATUS = "INVALID_STATUS";
}
