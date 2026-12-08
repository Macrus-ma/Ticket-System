package com.ticket.api.pay.client;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * 支付服务内部接口。订单服务只负责“下单/查单/退款”，不接触支付渠道细节。
 */
@FeignClient(name = "ticket-pay-service")
public interface PayClient {

    @PostMapping("/internal/payments")
    Result<PayBillDTO> createPayment(@RequestBody PayCreateCommand command);

    @GetMapping("/internal/payments/orders/{orderNumber}")
    Result<PayBillDTO> getByOrderNumber(@PathVariable("orderNumber") String orderNumber);

    @PostMapping("/internal/refunds")
    Result<RefundBillDTO> refund(@RequestBody RefundCommand command);
}
