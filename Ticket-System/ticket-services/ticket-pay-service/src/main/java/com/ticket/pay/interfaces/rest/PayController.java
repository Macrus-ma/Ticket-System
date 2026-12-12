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
 * 支付对外接口。
 * /pay/callback/mock 是模拟渠道回调，无鉴权（与真实渠道回调一致），仅用于本地演示。
 */
@Tag(name = "支付服务", description = "支付单创建/查询、Mock 渠道回调、退款")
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

    @Operation(summary = "创建支付单", description = "支付单幂等：同一订单重复调用复用已有支付单；channel=mock 时直接返回模拟收银台地址")
    @PostMapping("/payments")
    public Result<PayInfoResponse> createPayment(@Valid @RequestBody CreatePaymentRequest request) {
        PaymentCreation creation = paymentApplicationService.createForUser(request.orderNumber(), request.channel());
        PayBill payBill = creation.payBill();
        return Result.ok(new PayInfoResponse(
                payBill.getOutOrderNo(), creation.payUrl(), payBill.getChannel(), payBill.getAmount()));
    }

    @Operation(summary = "按订单号查询支付单", description = "只能查自己订单的支付单")
    @GetMapping("/payments/orders/{orderNumber}")
    public Result<PayBillDTO> getPayment(@PathVariable("orderNumber") String orderNumber) {
        PayBill payBill = paymentApplicationService.getOwnedByOrderNumber(orderNumber);
        return Result.ok(PayAssembler.toPayBillDTO(payBill));
    }

    @Operation(summary = "Mock 渠道回调", description = "模拟第三方支付回调，无鉴权（与真实渠道一致）；重复回调幂等，会回写订单与库存")
    @PostMapping("/callback/mock")
    public Result<Void> mockCallback(@Valid @RequestBody MockCallbackRequest request) {
        callbackApplicationService.handleMockCallback(
                new MockCallbackCommand(request.outOrderNo(), request.tradeNumber(), request.amount()));
        return Result.ok();
    }

    @Operation(summary = "发起退款", description = "只能退自己的订单；退款成功回写订单状态并释放库存")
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
