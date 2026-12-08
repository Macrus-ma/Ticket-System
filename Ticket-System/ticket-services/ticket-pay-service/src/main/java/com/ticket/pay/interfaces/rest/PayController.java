package com.ticket.pay.interfaces.rest;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.MockCallbackCommand;
import com.ticket.pay.application.PaymentApplicationService;
import com.ticket.pay.application.PaymentCallbackApplicationService;
import com.ticket.pay.application.PaymentCreation;
import com.ticket.pay.application.RefundApplicationService;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.interfaces.assembler.PayAssembler;
import com.ticket.pay.interfaces.dto.CreatePaymentRequest;
import com.ticket.pay.interfaces.dto.MockCallbackRequest;
import com.ticket.pay.interfaces.dto.PayInfoResponse;
import com.ticket.pay.interfaces.dto.RefundRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付对外接口。
 * /pay/callback/mock 是模拟渠道回调，无鉴权（与真实渠道回调一致），仅用于本地演示。
 */
@RestController
@RequestMapping("/pay")
public class PayController {

    private final PaymentApplicationService paymentApplicationService;
    private final PaymentCallbackApplicationService callbackApplicationService;
    private final RefundApplicationService refundApplicationService;

    public PayController(PaymentApplicationService paymentApplicationService,
                         PaymentCallbackApplicationService callbackApplicationService,
                         RefundApplicationService refundApplicationService) {
        this.paymentApplicationService = paymentApplicationService;
        this.callbackApplicationService = callbackApplicationService;
        this.refundApplicationService = refundApplicationService;
    }

    @PostMapping("/payments")
    public Result<PayInfoResponse> createPayment(@Valid @RequestBody CreatePaymentRequest request) {
        PaymentCreation creation = paymentApplicationService.createForUser(request.orderNumber(), request.channel());
        PayBill payBill = creation.payBill();
        return Result.ok(new PayInfoResponse(
                payBill.getOutOrderNo(), creation.payUrl(), payBill.getChannel(), payBill.getAmount()));
    }

    @GetMapping("/payments/orders/{orderNumber}")
    public Result<PayBillDTO> getPayment(@PathVariable("orderNumber") String orderNumber) {
        PayBill payBill = paymentApplicationService.getOwnedByOrderNumber(orderNumber);
        return Result.ok(PayAssembler.toPayBillDTO(payBill));
    }

    @PostMapping("/callback/mock")
    public Result<Void> mockCallback(@Valid @RequestBody MockCallbackRequest request) {
        callbackApplicationService.handleMockCallback(
                new MockCallbackCommand(request.outOrderNo(), request.tradeNumber(), request.amount()));
        return Result.ok();
    }

    @PostMapping("/refunds")
    public Result<RefundBillDTO> refund(@Valid @RequestBody RefundRequest request) {
        Long userId = UserContext.requireUserId();
        PayBill payBill = paymentApplicationService.getByOrderNumber(request.orderNumber());
        if (!userId.equals(payBill.getUserId())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权退还他人的订单");
        }
        RefundBill refundBill = refundApplicationService.refund(
                new RefundCommand(request.orderNumber(), request.amount(), request.reason()));
        return Result.ok(PayAssembler.toRefundBillDTO(refundBill));
    }
}
