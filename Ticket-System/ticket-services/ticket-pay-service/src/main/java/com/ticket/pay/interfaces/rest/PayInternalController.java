package com.ticket.pay.interfaces.rest;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.Result;
import com.ticket.pay.application.PaymentApplicationService;
import com.ticket.pay.application.RefundApplicationService;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.interfaces.assembler.PayAssembler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付内部接口，路径必须与 ticket-api 的 PayClient 完全一致，只允许订单服务调用。
 */
@RestController
@RequestMapping("/internal")
public class PayInternalController {

    private final PaymentApplicationService paymentApplicationService;
    private final RefundApplicationService refundApplicationService;

    public PayInternalController(PaymentApplicationService paymentApplicationService,
                                 RefundApplicationService refundApplicationService) {
        this.paymentApplicationService = paymentApplicationService;
        this.refundApplicationService = refundApplicationService;
    }

    @PostMapping("/payments")
    public Result<PayBillDTO> createPayment(@RequestBody PayCreateCommand command) {
        PayBill payBill = paymentApplicationService.createPayment(command);
        return Result.ok(PayAssembler.toPayBillDTO(payBill));
    }

    @GetMapping("/payments/orders/{orderNumber}")
    public Result<PayBillDTO> getByOrderNumber(@PathVariable("orderNumber") String orderNumber) {
        PayBill payBill = paymentApplicationService.getByOrderNumber(orderNumber);
        return Result.ok(PayAssembler.toPayBillDTO(payBill));
    }

    @PostMapping("/refunds")
    public Result<RefundBillDTO> refund(@RequestBody RefundCommand command) {
        RefundBill refundBill = refundApplicationService.refund(command);
        return Result.ok(PayAssembler.toRefundBillDTO(refundBill));
    }
}
