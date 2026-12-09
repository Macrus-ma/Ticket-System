package com.ticket.order.interfaces.dto;

import com.ticket.order.domain.model.ReconcileRecord;

import java.time.LocalDateTime;

/**
 * 对账落库记录视图。
 */
public record ReconcileRecordDTO(
        String orderNumber,
        String type,
        String severity,
        String detail,
        LocalDateTime checkedAt,
        LocalDateTime createTime
) {

    public static ReconcileRecordDTO from(ReconcileRecord record) {
        return new ReconcileRecordDTO(
                record.getOrderNumber(),
                record.getType() == null ? null : record.getType().name(),
                record.getSeverity() == null ? null : record.getSeverity().name(),
                record.getDetail(),
                record.getCheckedAt(),
                record.getCreateTime());
    }
}
