package com.ticket.api.ticket.event;

/**
 * 支付成功事件中的单张票快照。证件号只传脱敏值，票务服务结合下单准入时保存的
 * 证件哈希/后四位出票；历史补票场景没有准入记录时才退回脱敏值的后四位。
 */
public record OrderPaidTicket(
        Long ticketUserId,
        String name,
        String maskedIdNumber,
        String seatNo,
        String seatInfo
) {
}
