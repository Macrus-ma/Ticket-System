package com.ticket.api.ticket.client;

import com.ticket.api.ticket.dto.PurchaseAdmissionCommand;
import com.ticket.api.ticket.dto.PurchaseAdmissionResult;
import com.ticket.api.ticket.dto.TicketChangeOptionDTO;
import com.ticket.api.ticket.dto.TicketChangeCommandDTO;
import com.ticket.api.ticket.dto.TicketChangeResultDTO;
import com.ticket.api.ticket.dto.TicketInfoDTO;
import com.ticket.api.ticket.dto.TicketRefundResultDTO;
import com.ticket.api.ticket.dto.TicketRefundQuoteDTO;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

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

    /** 查询指定用户的电子票列表（Agent 只读工具使用）。 */
    @GetMapping("/internal/tickets/users/{userId}/tickets")
    Result<List<TicketInfoDTO>> listTickets(@PathVariable("userId") Long userId,
                                            @RequestParam(value = "status", required = false) Integer status,
                                            @RequestParam(value = "page", defaultValue = "1") int page,
                                            @RequestParam(value = "size", defaultValue = "10") int size);

    /** 按票码查询并校验归属。 */
    @GetMapping("/internal/tickets/{ticketCode}/owned")
    Result<TicketInfoDTO> getOwnedTicket(@PathVariable("ticketCode") String ticketCode,
                                         @RequestParam("userId") Long userId);

    /** 退票试算，不冻结票。 */
    @GetMapping("/internal/tickets/{ticketCode}/refund-quote")
    Result<TicketRefundQuoteDTO> refundQuote(@PathVariable("ticketCode") String ticketCode,
                                             @RequestParam("userId") Long userId);

    /** 查询指定票的可改签场次/票档与票价差。 */
    @GetMapping("/internal/tickets/{ticketCode}/change-options")
    Result<List<TicketChangeOptionDTO>> changeOptions(@PathVariable("ticketCode") String ticketCode,
                                                      @RequestParam("userId") Long userId);

    /** 按票退票（写操作，必须先在 Agent 确认卡片批准）。 */
    @PostMapping("/internal/tickets/{ticketCode}/refund")
    Result<TicketRefundResultDTO> refundTicket(@PathVariable("ticketCode") String ticketCode,
                                               @RequestParam("userId") Long userId);

    /** 按票改签（写操作，必须先在 Agent 确认卡片批准）。 */
    @PostMapping("/internal/tickets/{ticketCode}/change")
    Result<TicketChangeResultDTO> changeTicket(@PathVariable("ticketCode") String ticketCode,
                                               @RequestParam("userId") Long userId,
                                               @RequestBody TicketChangeCommandDTO command);
}
