package com.ticket.pay.interfaces.rest;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.ticket.client.TicketClient;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.PaymentCreation;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.interfaces.assembler.PayAssembler;
import com.ticket.pay.interfaces.dto.CreatePaymentRequest;
import com.ticket.pay.interfaces.dto.PayInfoResponse;
import com.ticket.pay.interfaces.dto.RefundRequest;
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
 * 支付对外接口。
 */
@Tag(name = "支付服务", description = "支付单创建/查询、Mock 渠道回调、退款")
@RestController
@RequestMapping("/pay")
public class PayController {

    private final PaymentService paymentService;
    private final RefundService refundService;
    private final TicketClient ticketClient;

    public PayController(PaymentService paymentService,
                         RefundService refundService, TicketClient ticketClient) {
        this.paymentService = paymentService;
        this.refundService = refundService;
        this.ticketClient = ticketClient;
    }

    @Operation(summary = "创建支付单", description = "支付单幂等：同一订单重复调用复用已有支付单；channel=mock 时直接返回模拟收银台地址")
    @PostMapping("/payments")
    public Result<PayInfoResponse> createPayment(
            @Valid
            @RequestBody CreatePaymentRequest request) {
        PaymentCreation creation = paymentService.createForUser(request.orderNumber(), request.channel());
        PayBill payBill = creation.payBill();
        return Result.ok(new PayInfoResponse(
                payBill.getOutOrderNo(), creation.payUrl(), payBill.getChannel(), payBill.getAmount()));
    }

    @Operation(summary = "按订单号查询支付单", description = "只能查自己订单的支付单")
    @GetMapping("/payments/orders/{orderNumber}")
    public Result<PayBillDTO> getPayment(@PathVariable("orderNumber") String orderNumber) {
        PayBill payBill = paymentService.getOwnedByOrderNumber(orderNumber);
        return Result.ok(PayAssembler.toPayBillDTO(payBill));
    }

    @Operation(summary = "整单退款（仅 ADMIN，无票历史订单）", description = "仅管理员可调用，且订单尚未出票；金额可省略，指定时必须等于实付金额。退款成功后释放整单库存。已出票订单必须走票务退票接口。")
    @PostMapping("/refunds")
    public Result<RefundBillDTO> refund(
            @Valid
            @RequestBody RefundRequest request) {
        UserContext.requireAdmin();
        Boolean issued = RemoteResults.requireSuccess(ticketClient.hasTickets(request.orderNumber()));
        if (Boolean.TRUE.equals(issued)) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "该订单已出票，请通过票务退票流程办理");
        }
        RefundBill refundBill = refundService.refund(
                new RefundCommand(request.orderNumber(), request.amount(), request.reason()));
        return Result.ok(PayAssembler.toRefundBillDTO(refundBill));
    }
}
