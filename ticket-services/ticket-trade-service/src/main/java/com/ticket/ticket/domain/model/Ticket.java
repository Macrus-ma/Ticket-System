package com.ticket.ticket.domain.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电子票领域模型。票码是入场唯一凭据，证件号只保留后 4 位与带密钥哈希。
 * 改签会更新当前场次/票档/座位快照与 changeCount；状态 1可入场 2已核销 3退款中 4已退款。
 */
public record Ticket(
        Long id,
        String ticketCode,
        String orderNumber,
        Long ticketUserId,
        Long userId,
        Long programId,
        Long showTimeId,
        Long categoryId,
        String categoryName,
        String programTitle,
        String venueName,
        LocalDateTime showTime,
        String seatNo,
        String seatInfo,
        BigDecimal price,
        String holderName,
        Integer idType,
        String idLast4,
        String idHash,
        Integer status,
        Integer changeCount,
        LocalDateTime issuedAt,
        LocalDateTime usedAt,
        LocalDateTime refundedAt
) {

    public static final int STATUS_VALID = 1;
    public static final int STATUS_USED = 2;
    public static final int STATUS_REFUNDING = 3;
    public static final int STATUS_REFUNDED = 4;
    public static final int STATUS_CHANGING = 5;

    public static String statusDescription(Integer status) {
        if (status == null) {
            return "未知状态";
        }
        return switch (status) {
            case STATUS_VALID -> "可入场";
            case STATUS_USED -> "已核销";
            case STATUS_REFUNDING -> "退款中";
            case STATUS_REFUNDED -> "已退款";
            case STATUS_CHANGING -> "改签处理中";
            default -> "未知状态";
        };
    }

    /** 改签完成后的票面：场次、票档、座位与票面价格替换为目标票档，改签次数加一，状态恢复可入场 */
    public Ticket afterChange(Long newShowTimeId, LocalDateTime newShowTime, Long newCategoryId,
                              String newCategoryName, String newSeatNo, String newSeatInfo, BigDecimal newPrice) {
        return new Ticket(id, ticketCode, orderNumber, ticketUserId, userId, programId, newShowTimeId,
                newCategoryId, newCategoryName, programTitle, venueName, newShowTime, newSeatNo, newSeatInfo,
                newPrice == null ? price : newPrice, holderName, idType, idLast4, idHash, STATUS_VALID,
                (changeCount == null ? 0 : changeCount) + 1, issuedAt, usedAt, refundedAt);
    }
}
