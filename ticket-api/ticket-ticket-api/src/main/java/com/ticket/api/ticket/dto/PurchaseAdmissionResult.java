package com.ticket.api.ticket.dto;

import java.time.LocalDateTime;

/**
 * 准入结果。额度已预占，订单超时/取消/失败时必须调用释放接口或等待票务侧过期回收。
 */
public record PurchaseAdmissionResult(
        String orderNumber,
        LocalDateTime expireAt
) {
}
