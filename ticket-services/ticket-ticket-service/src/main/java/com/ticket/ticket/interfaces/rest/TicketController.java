package com.ticket.ticket.interfaces.rest;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.ticket.application.TicketQrCodeService;
import com.ticket.ticket.application.TicketQueryService;
import com.ticket.ticket.application.TicketRefundService;
import com.ticket.ticket.application.TicketChangeService;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.service.TicketRefundPolicy;
import com.ticket.ticket.interfaces.dto.ChangeTicketRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 用户电子票接口：票夹、详情与二维码。所有接口都只允许查看自己的票。
 */
@Tag(name = "票务服务-电子票", description = "我的电子票、票面详情与入场二维码")
@RestController
@RequestMapping("/ticket")
public class TicketController {

    private final TicketQueryService queryService;
    private final TicketQrCodeService qrCodeService;
    private final TicketRefundService ticketRefundService;
    private final TicketChangeService ticketChangeService;

    public TicketController(TicketQueryService queryService, TicketQrCodeService qrCodeService,
                            TicketRefundService ticketRefundService,
                            TicketChangeService ticketChangeService) {
        this.queryService = queryService;
        this.qrCodeService = qrCodeService;
        this.ticketRefundService = ticketRefundService;
        this.ticketChangeService = ticketChangeService;
    }

    @Operation(summary = "我的电子票分页", description = "可按票状态筛选，size 最大 100")
    @GetMapping("/tickets")
    public Result<PageResult<TicketView>> list(
            @RequestParam(value = "status", required = false) Integer status,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "10") int size) {
        Long userId = UserContext.requireUserId();
        PageResult<Ticket> result = queryService.listMine(userId, status, page, size);
        return Result.ok(PageResult.of(result.records().stream().map(this::toView).toList(),
                result.total(), result.page(), result.size()));
    }

    @Operation(summary = "电子票详情")
    @GetMapping("/tickets/{ticketCode}")
    public Result<TicketView> detail(@PathVariable("ticketCode") String ticketCode) {
        return Result.ok(toView(queryService.getOwned(ticketCode, UserContext.requireUserId())));
    }

    @Operation(summary = "电子票入场二维码", description = "返回签名后的二维码内容与 PNG Base64，只允许票主获取")
    @GetMapping("/tickets/{ticketCode}/qrcode")
    public Result<QrCodeView> qrcode(@PathVariable("ticketCode") String ticketCode) {
        Ticket ticket = queryService.getOwned(ticketCode, UserContext.requireUserId());
        String content = qrCodeService.content(ticket.ticketCode());
        return Result.ok(new QrCodeView(ticket.ticketCode(), content, qrCodeService.pngBase64(content)));
    }

    @Operation(summary = "申请按票退票", description = "按距开演时间计算手续费并冻结票，随后调用支付部分退款、释放库存与额度、回写订单台账")
    @PostMapping("/tickets/{ticketCode}/refund")
    public Result<RefundView> refund(@PathVariable("ticketCode") String ticketCode) {
        return Result.ok(toRefundView(ticketRefundService.requestRefund(
                ticketCode, UserContext.requireUserId())));
    }

    @Operation(summary = "退票试算", description = "返回当前时间点的手续费率、手续费与实退金额，不冻结票")
    @GetMapping("/tickets/{ticketCode}/refund-quote")
    public Result<RefundQuoteView> refundQuote(@PathVariable("ticketCode") String ticketCode) {
        TicketRefundPolicy.RefundQuote quote = ticketRefundService.quoteRefund(
                ticketCode, UserContext.requireUserId());
        return Result.ok(new RefundQuoteView(quote.feeRate(), quote.feeAmount(), quote.refundAmount()));
    }

    @Operation(summary = "查询退款申请", description = "只能查看自己的退款申请，用于退款处理中轮询")
    @GetMapping("/refunds/{refundNo}")
    public Result<RefundView> refundDetail(@PathVariable("refundNo") String refundNo) {
        return Result.ok(toRefundView(ticketRefundService.getOwnedRefund(
                refundNo, UserContext.requireUserId())));
    }

    @Operation(summary = "同价改签", description = "仅同节目、同票档名、同价格、每票一次、开演前 2 小时；需传目标场次与座位")
    @PostMapping("/tickets/{ticketCode}/change")
    public Result<ChangeView> change(@PathVariable("ticketCode") String ticketCode,
                                     @Valid @RequestBody ChangeTicketRequest request) {
        return Result.ok(toChangeView(ticketChangeService.requestChange(ticketCode,
                UserContext.requireUserId(), request.toShowTimeId(), request.toSeatNos())));
    }

    @Operation(summary = "可用改签场次", description = "返回同票档名同价且仍可售的目标场次，供前端选座前展示")
    @GetMapping("/tickets/{ticketCode}/change-options")
    public Result<List<ChangeOptionView>> changeOptions(@PathVariable("ticketCode") String ticketCode) {
        return Result.ok(ticketChangeService.listChangeOptions(ticketCode, UserContext.requireUserId()).
                stream().
                map(option -> new ChangeOptionView(option.showTimeId(), option.showTime(),
                        option.categoryId(), option.categoryName(), option.price())).
                toList());
    }

    @Operation(summary = "查询改签申请", description = "只能查看自己的改签申请")
    @GetMapping("/changes/{changeNo}")
    public Result<ChangeView> changeDetail(@PathVariable("changeNo") String changeNo) {
        return Result.ok(toChangeView(ticketChangeService.getOwnedChange(
                changeNo, UserContext.requireUserId())));
    }

    private TicketView toView(Ticket ticket) {
        return new TicketView(ticket.ticketCode(), ticket.orderNumber(), ticket.programId(),
                ticket.showTimeId(), ticket.categoryId(), ticket.seatNo(), ticket.programTitle(), ticket.venueName(),
                ticket.showTime(), ticket.categoryName(), ticket.seatInfo(), ticket.holderName(), ticket.price(),
                ticket.status(), Ticket.statusDescription(ticket.status()), ticket.changeCount(),
                ticket.issuedAt(), ticket.usedAt());
    }

    private RefundView toRefundView(TicketRefund refund) {
        return new RefundView(refund.refundNo(), refund.ticketCode(), refund.orderNumber(),
                refund.paidAmount(), refund.feeAmount(), refund.refundAmount(), refund.feeRate(),
                refund.status(), refundStatusDescription(refund.status()), refund.reason(),
                refund.failReason(), refund.retryCount(), refund.completedAt());
    }

    private String refundStatusDescription(Integer status) {
        if (status == null) {
            return "未知状态";
        }
        return switch (status) {
            case TicketRefund.STATUS_PROCESSING -> "退款处理中";
            case TicketRefund.STATUS_SUCCESS -> "退款成功";
            case TicketRefund.STATUS_FAILED -> "退款失败";
            default -> "未知状态";
        };
    }

    private ChangeView toChangeView(TicketChange change) {
        return new ChangeView(change.changeNo(), change.ticketCode(), change.status(),
                changeStatusDescription(change.status()), change.fromShowTimeId(), change.toShowTimeId(),
                change.fromShowTime(), change.toShowTime(), change.fromCategoryName(), change.toCategoryName(),
                change.fromSeatInfo(), change.toSeatInfo(), change.failReason(), change.retryCount(),
                change.completedAt());
    }

    private String changeStatusDescription(Integer status) {
        if (status == null) {
            return "未知状态";
        }
        return switch (status) {
            case TicketChange.STATUS_PROCESSING -> "改签处理中";
            case TicketChange.STATUS_SUCCESS -> "改签成功";
            case TicketChange.STATUS_FAILED -> "改签失败";
            default -> "未知状态";
        };
    }

    public record TicketView(
            String ticketCode,
            String orderNumber,
            Long programId,
            Long showTimeId,
            Long categoryId,
            String seatNo,
            String programTitle,
            String venueName,
            LocalDateTime showTime,
            String categoryName,
            String seatInfo,
            String holderName,
            BigDecimal price,
            Integer status,
            String statusDescription,
            Integer changeCount,
            LocalDateTime issuedAt,
            LocalDateTime usedAt) {
    }

    public record QrCodeView(String ticketCode, String content, String imageBase64) {
    }

    public record RefundView(
            String refundNo,
            String ticketCode,
            String orderNumber,
            BigDecimal paidAmount,
            BigDecimal feeAmount,
            BigDecimal refundAmount,
            BigDecimal feeRate,
            Integer status,
            String statusDescription,
            String reason,
            String failReason,
            Integer retryCount,
            LocalDateTime completedAt) {
    }

    public record RefundQuoteView(BigDecimal feeRate, BigDecimal feeAmount, BigDecimal refundAmount) {
    }

    public record ChangeOptionView(Long showTimeId, LocalDateTime showTime, Long categoryId,
                                   String categoryName, BigDecimal price) {
    }

    public record ChangeView(
            String changeNo,
            String ticketCode,
            Integer status,
            String statusDescription,
            Long fromShowTimeId,
            Long toShowTimeId,
            LocalDateTime fromShowTime,
            LocalDateTime toShowTime,
            String fromCategoryName,
            String toCategoryName,
            String fromSeatInfo,
            String toSeatInfo,
            String failReason,
            Integer retryCount,
            LocalDateTime completedAt) {
    }
}
