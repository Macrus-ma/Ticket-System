package com.ticket.trade.controller.ticket;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.ticket.dto.PurchaseAdmissionCommand;
import com.ticket.api.ticket.dto.PurchaseAdmissionResult;
import com.ticket.api.ticket.dto.TicketChangeCommandDTO;
import com.ticket.api.ticket.dto.TicketChangeOptionDTO;
import com.ticket.api.ticket.dto.TicketChangeResultDTO;
import com.ticket.api.ticket.dto.TicketInfoDTO;
import com.ticket.api.ticket.dto.TicketRefundQuoteDTO;
import com.ticket.api.ticket.dto.TicketRefundResultDTO;
import com.ticket.common.core.api.Result;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.rule.ticket.TicketRefundPolicy;
import com.ticket.trade.service.ticket.PurchaseAdmissionService;
import com.ticket.trade.service.ticket.TicketChangePaymentService;
import com.ticket.trade.service.ticket.TicketChangeQueryService;
import com.ticket.trade.service.ticket.TicketChangeService;
import com.ticket.trade.service.ticket.TicketQueryService;
import com.ticket.trade.service.ticket.TicketRefundService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 票务服务内部接口，只允许其他服务通过服务身份调用，网关不暴露 /internal/**。
 */
@Tag(name = "内部-票务", description = "下单准入与额度释放，仅供订单服务调用")
@RestController
@RequestMapping("/internal/tickets")
@RequiredArgsConstructor
public class InternalTicketController {

    private final PurchaseAdmissionService admissionService;
    private final TicketQueryService ticketQueryService;
    private final TicketRefundService ticketRefundService;
    private final TicketChangeService ticketChangeService;
    private final TicketChangePaymentService ticketChangePaymentService;
    private final TicketChangeQueryService ticketChangeQueryService;

    @Operation(summary = "下单准入", description = "风控评估 + 验证码校验 + 实名限购额度预占，按订单号幂等")
    @PostMapping("/purchase-admissions")
    public Result<PurchaseAdmissionResult> admit(@Valid
                                                 @RequestBody PurchaseAdmissionCommand command) {
        return Result.ok(admissionService.admit(command));
    }

    @Operation(summary = "释放额度预占", description = "取消/超时/补偿失败时调用；只释放未支付的占位，按订单号幂等")
    @PostMapping("/purchase-admissions/{orderNumber}/release")
    public Result<Void> release(@PathVariable("orderNumber") String orderNumber) {
        admissionService.release(orderNumber);
        return Result.ok();
    }

    @Operation(summary = "查询订单是否已出票（内部）", description = "供支付服务旧整单退款入口做前置校验")
    @GetMapping("/orders/{orderNumber}/issued")
    public Result<Boolean> hasTickets(@PathVariable("orderNumber") String orderNumber) {
        return Result.ok(ticketQueryService.hasTickets(orderNumber));
    }

    @Operation(summary = "用户电子票列表（内部）", description = "Agent 只读工具按用户查询票夹")
    @GetMapping("/users/{userId}/tickets")
    public Result<List<TicketInfoDTO>> listTickets(@PathVariable("userId") Long userId,
                                                   @RequestParam(value = "status", required = false) Integer status,
                                                   @RequestParam(value = "page", defaultValue = "1") int page,
                                                   @RequestParam(value = "size", defaultValue = "10") int size) {
        return Result.ok(ticketQueryService.listMine(userId, status, page, size).records().stream().
                map(this::toTicketInfo).toList());
    }

    @Operation(summary = "用户电子票详情（内部）", description = "按票码查询并校验归属")
    @GetMapping("/{ticketCode}/owned")
    public Result<TicketInfoDTO> getOwnedTicket(@PathVariable("ticketCode") String ticketCode,
                                                @RequestParam("userId") Long userId) {
        return Result.ok(toTicketInfo(ticketQueryService.getOwned(ticketCode, userId)));
    }

    @Operation(summary = "退票试算（内部）", description = "不冻结票，只返回当前时间点的手续费与实退金额")
    @GetMapping("/{ticketCode}/refund-quote")
    public Result<TicketRefundQuoteDTO> refundQuote(@PathVariable("ticketCode") String ticketCode,
                                                    @RequestParam("userId") Long userId) {
        TicketRefundPolicy.RefundQuote quote = ticketRefundService.quoteRefund(ticketCode, userId);
        return Result.ok(new TicketRefundQuoteDTO(quote.feeRate(), quote.feeAmount(), quote.refundAmount()));
    }

    @Operation(summary = "改签选项（内部）", description = "按票码查询可改签场次/票档与票价差")
    @GetMapping("/{ticketCode}/change-options")
    public Result<List<TicketChangeOptionDTO>> changeOptions(@PathVariable("ticketCode") String ticketCode,
                                                             @RequestParam("userId") Long userId) {
        return Result.ok(ticketChangeQueryService.listChangeOptions(ticketCode, userId).stream().
                map(option -> new TicketChangeOptionDTO(option.showTimeId(), option.showTime(),
                        option.categoryId(), option.categoryName(), option.price(), option.priceDiff())).
                toList());
    }

    @Operation(summary = "按票退票（内部）", description = "Agent 确认后执行；服务内按票状态幂等")
    @PostMapping("/{ticketCode}/refund")
    public Result<TicketRefundResultDTO> refund(@PathVariable("ticketCode") String ticketCode,
                                                @RequestParam("userId") Long userId) {
        return Result.ok(toRefundResult(ticketRefundService.requestRefund(ticketCode, userId)));
    }

    @Operation(summary = "按票改签（内部）", description = "Agent 确认后执行；服务内校验改签资格与差价")
    @PostMapping("/{ticketCode}/change")
    public Result<TicketChangeResultDTO> change(@PathVariable("ticketCode") String ticketCode,
                                                @RequestParam("userId") Long userId,
                                                @Valid
                                                @RequestBody TicketChangeCommandDTO command) {
        return Result.ok(toChangeResult(ticketChangeService.requestChange(ticketCode, userId,
                command.toShowTimeId(), command.toCategoryId(), command.toSeatNos(), command.channel())));
    }

    private TicketRefundResultDTO toRefundResult(TicketRefund refund) {
        return new TicketRefundResultDTO(refund.getRefundNo(), refund.getTicketCode(), refund.getPaidAmount(),
                refund.getFeeAmount(), refund.getRefundAmount(), refund.getFeeRate(), refund.getStatus(),
                refundStatus(refund.getStatus()), refund.getFailReason());
    }

    private TicketChangeResultDTO toChangeResult(TicketChange change) {
        PayBillDTO payBill = change.getStatus() != null
                && change.getStatus() == TicketChange.STATUS_PENDING_PAY
                ? ticketChangePaymentService.queryPayBill(change) : null;
        return new TicketChangeResultDTO(change.getChangeNo(), change.getTicketCode(), change.getStatus(),
                changeStatus(change.getStatus()), change.getFromShowTime(), change.getToShowTime(),
                change.getFromCategoryName(), change.getToCategoryName(), change.getFromPrice(), change.getToPrice(),
                change.getPriceDiff(), payBill == null ? null : payBill.payUrl(),
                payBill == null ? null : payBill.status(), change.getPayExpireAt(),
                change.getRefundStatus(), refundStatus(change.getRefundStatus()));
    }

    private String refundStatus(Integer status) {
        if (status == null) {
            return "未知状态";
        }
        return switch (status) {
            case 0 -> "无需退款";
            case TicketRefund.STATUS_PROCESSING -> "处理中";
            case TicketRefund.STATUS_SUCCESS -> "退款成功";
            case TicketRefund.STATUS_FAILED -> "退款失败";
            default -> "未知状态";
        };
    }

    private String changeStatus(Integer status) {
        if (status == null) {
            return "未知状态";
        }
        return switch (status) {
            case TicketChange.STATUS_PROCESSING -> "处理中";
            case TicketChange.STATUS_SUCCESS -> "改签成功";
            case TicketChange.STATUS_FAILED -> "改签失败";
            case TicketChange.STATUS_PENDING_PAY -> "待补款";
            default -> "未知状态";
        };
    }

    private TicketInfoDTO toTicketInfo(Ticket ticket) {
        return new TicketInfoDTO(ticket.getTicketCode(), ticket.getOrderNumber(), ticket.getProgramId(),
                ticket.getShowTimeId(), ticket.getCategoryId(), ticket.getSeatNo(), ticket.getProgramTitle(),
                ticket.getVenueName(), ticket.getShowTime(), ticket.getCategoryName(), ticket.getSeatInfo(),
                ticket.getHolderName(), ticket.getPrice(), ticket.getStatus(), Ticket.statusDescription(ticket.getStatus()),
                ticket.getChangeCount(), ticket.getIssuedAt(), ticket.getUsedAt());
    }
}
