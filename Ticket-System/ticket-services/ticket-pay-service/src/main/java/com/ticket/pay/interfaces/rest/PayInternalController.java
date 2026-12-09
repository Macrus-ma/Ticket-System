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

    /**
     * 对账专用：按订单号查支付单。没有支付单时 data 为 null（HTTP 仍 200），
     * 订单服务据此判定 PAY_BILL_MISSING，而不是把“没有支付单”当成调用失败。
     */
    @GetMapping("/bills/{orderNumber}")
    public Result<PayBillDTO> getBillByOrderNumber(@PathVariable("orderNumber") String orderNumber) {
        PayBill payBill = paymentApplicationService.findByOrderNumber(orderNumber);
        return Result.ok(payBill == null ? null : PayAssembler.toPayBillDTO(payBill));
    }

    /**
     * 对账专用：按订单号查退款单。没有退款单时 data 为 null，
     * 由订单服务结合支付单状态判断退款证据是否充分。
     */
    @GetMapping("/refunds/orders/{orderNumber}")
    public Result<RefundBillDTO> getRefundBillByOrderNumber(@PathVariable("orderNumber") String orderNumber) {
        RefundBill refundBill = refundApplicationService.findByOrderNumber(orderNumber);
        return Result.ok(refundBill == null ? null : PayAssembler.toRefundBillDTO(refundBill));
    }
}
