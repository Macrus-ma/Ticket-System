package com.ticket.pay.interfaces.rest;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.Result;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.interfaces.assembler.PayAssembler;
import com.ticket.pay.application.PaymentService;
import com.ticket.pay.application.RefundService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付内部接口，路径必须与 ticket-api 的 PayClient 完全一致，只允许订单服务调用。
 */
@Tag(name = "内部-支付", description = "服务间调用，必须与 PayClient 一致；网关不路由 /internal/**，只能直连本服务")
@RestController
@RequestMapping("/internal")
public class PayInternalController {

    private final PaymentService paymentService;
    private final RefundService refundService;

    public PayInternalController(PaymentService paymentService,
                                 RefundService refundService) {
        this.paymentService = paymentService;
        this.refundService = refundService;
    }

    @Operation(summary = "创建支付单（内部）")
    @PostMapping("/payments")
    public Result<PayBillDTO> createPayment(
            @Valid
            @RequestBody PayCreateCommand command) {
        PayBill payBill = paymentService.createPayment(command);
        return Result.ok(PayAssembler.toPayBillDTO(payBill));
    }

    @Operation(summary = "按订单号查支付单（内部）", description = "不做归属校验，调用方为订单服务")
    @GetMapping("/payments/orders/{orderNumber}")
    public Result<PayBillDTO> getByOrderNumber(@PathVariable("orderNumber") String orderNumber) {
        PayBill payBill = paymentService.getByOrderNumber(orderNumber);
        return Result.ok(PayAssembler.toPayBillDTO(payBill));
    }

    @Operation(summary = "发起退款（内部）")
    @PostMapping("/refunds")
    public Result<RefundBillDTO> refund(
            @Valid
            @RequestBody RefundCommand command) {
        RefundBill refundBill = refundService.refund(command);
        return Result.ok(PayAssembler.toRefundBillDTO(refundBill));
    }

    /**
     * 对账专用：按订单号查支付单。没有支付单时 data 为 null（HTTP 仍 200），
     * 订单服务据此判定 PAY_BILL_MISSING，而不是把“没有支付单”当成调用失败。
     */
    @Operation(summary = "对账用：查支付单（内部）", description = "没有支付单时 data 为 null 且 HTTP 200，供对账判定 PAY_BILL_MISSING")
    @GetMapping("/bills/{orderNumber}")
    public Result<PayBillDTO> getBillByOrderNumber(@PathVariable("orderNumber") String orderNumber) {
        // 对账契约：没有支付单时 data=null 且 HTTP 200，把“没有”与“查询失败”区分开
        return Result.ok(paymentService.findByOrderNumber(orderNumber).
                map(PayAssembler::toPayBillDTO).
                orElse(null));
    }

    /**
     * 对账专用：按订单号查退款单。没有退款单时 data 为 null，
     * 由订单服务结合支付单状态判断退款证据是否充分。
     */
    @Operation(summary = "对账用：查退款单（内部）", description = "没有退款单时 data 为 null 且 HTTP 200")
    @GetMapping("/refunds/orders/{orderNumber}")
    public Result<RefundBillDTO> getRefundBillByOrderNumber(@PathVariable("orderNumber") String orderNumber) {
        return Result.ok(refundService.findByOrderNumber(orderNumber).
                map(PayAssembler::toRefundBillDTO).
                orElse(null));
    }

    @Operation(summary = "对账/回查用：按退款请求号查退款单（内部）", description = "没有退款单时 data 为 null 且 HTTP 200")
    @GetMapping("/refunds/requests/{refundRequestNo}")
    public Result<RefundBillDTO> getRefundByRequestNo(@PathVariable("refundRequestNo") String refundRequestNo) {
        return Result.ok(refundService.findByRefundRequestNo(refundRequestNo).
                map(PayAssembler::toRefundBillDTO).
                orElse(null));
    }
}
