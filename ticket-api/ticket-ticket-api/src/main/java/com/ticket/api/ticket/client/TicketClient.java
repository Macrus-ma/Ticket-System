package com.ticket.api.ticket.client;

import com.ticket.api.ticket.dto.PurchaseAdmissionCommand;
import com.ticket.api.ticket.dto.PurchaseAdmissionResult;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * 票务服务内部接口。订单服务在下单准入、释放额度与出票补偿时调用。
 */
@FeignClient(name = "ticket-trade-service", contextId = "ticketClient")
public interface TicketClient {

    /** 下单准入：风控评估 + 验证码校验 + 实名限购额度预占，按订单号幂等 */
    @PostMapping("/internal/tickets/purchase-admissions")
    Result<PurchaseAdmissionResult> admitPurchase(@RequestBody PurchaseAdmissionCommand command);

    /** 释放尚未支付的额度预占；已确认的额度不会释放，按订单号幂等 */
    @PostMapping("/internal/tickets/purchase-admissions/{orderNumber}/release")
    Result<Void> releasePurchase(@PathVariable("orderNumber") String orderNumber);

    /** 订单是否已出票；支付服务旧整单退款入口据此拒绝“已出票订单走整单退款” */
    @GetMapping("/internal/tickets/orders/{orderNumber}/issued")
    Result<Boolean> hasTickets(@PathVariable("orderNumber") String orderNumber);
}
