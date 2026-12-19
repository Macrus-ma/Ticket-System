package com.ticket.ticket.application;

import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.ChangePayCreateCommand;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.repository.TicketChangeRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.ticket.infrastructure.config.TicketProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * 改签编排：同节目内任意票档/场次可改，每票一次，开演前 2 小时截止，只结算票价差。
 * 提交时先锁定目标库存/座位，按服务端票价生成差额结算单；补款进入待补款由定时任务轮询支付单，
 * 补款成功/无差额完成换票，补款超时撤销；退差与迟到支付退款走独立可重试子流程。
 */
@Service
@RequiredArgsConstructor
public class TicketChangeService {

    private static final Logger log = LoggerFactory.getLogger(TicketChangeService.class);
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final TicketRepository tickets;
    private final TicketChangeRepository changes;
    private final TicketChangePersistenceService persistence;
    private final ProgramClient programClient;
    private final QuotaReservationService quotaReservationService;
    private final TicketProperties properties;
    private final PayClient payClient;

    public TicketChange requestChange(String ticketCode, Long userId, Long toShowTimeId, Long toCategoryId,
                                      List<String> toSeatNos, String channel) {
        Ticket ticket = tickets.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权改签他人的电子票");
        }
        if (ticket.status() == Ticket.STATUS_CHANGING) {
            return changes.findLatestByTicketId(ticket.id()).
                    orElseThrow(() -> new BusinessException(ResultCode.TICKET_STATUS_INVALID, "改签处理中，请稍后查询"));
        }
        if (ticket.status() != Ticket.STATUS_VALID) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    ticket.status() == Ticket.STATUS_USED ? "已核销的电子票不能改签" : "当前电子票状态不支持改签");
        }
        if (ticket.changeCount() != null && ticket.changeCount() >= 1) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "每张电子票仅可改签一次");
        }
        LocalDateTime now = LocalDateTime.now();
        if (ticket.showTime() == null || !now.isBefore(ticket.showTime().minusHours(2))) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "开演前 2 小时已截止改签");
        }
        if (toShowTimeId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请选择改签目标场次");
        }
        List<String> targetSeats = normalizeSeats(toSeatNos, ticket.seatNo());
        List<ShowTimeDTO> showTimes = RemoteResults.requireSuccess(programClient.listShowTimes(ticket.programId()));
        ShowTimeDTO targetShow = showTimes == null ? null : showTimes.stream().
                filter(show -> Objects.equals(show.id(), toShowTimeId)).
                findFirst().
                orElse(null);
        if (targetShow == null || !Integer.valueOf(1).equals(targetShow.status())
                || targetShow.showTime() == null || !targetShow.showTime().isAfter(now)) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "目标场次不存在或已停售");
        }
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(
                programClient.listCategories(ticket.programId()));
        TicketCategoryDTO targetCategory = resolveTargetCategory(ticket, toShowTimeId, toCategoryId, categories);
        validateTargetCategory(ticket, toShowTimeId, targetCategory);
        BigDecimal fromPrice = requireTicketPrice(ticket);
        BigDecimal toPrice = targetCategory.price();
        BigDecimal priceDiff = toPrice.subtract(fromPrice);
        quotaReservationService.checkChangeQuota(ticket.orderNumber(), ticket.ticketUserId(), toShowTimeId,
                properties.getQuota().getMaxPerAccount(), properties.getQuota().getMaxPerId());
        String changeNo = nextChangeNo(ticket);
        TicketChange change = new TicketChange(null, changeNo, ticket.id(), ticket.ticketCode(),
                ticket.orderNumber(), ticket.userId(), ticket.programId(), ticket.showTimeId(), toShowTimeId,
                ticket.categoryId(), targetCategory.id(), ticket.categoryName(), targetCategory.name(),
                ticket.showTime(), targetShow.showTime(), ticket.seatNo(),
                targetSeats.isEmpty() ? null : targetSeats.getFirst(), ticket.seatInfo(),
                targetSeats.isEmpty() ? "未指定座位" : "改签座位待确认",
                TicketChange.STATUS_PROCESSING, "", 0, now, null, now,
                fromPrice, toPrice, priceDiff,
                channel == null ? "" : channel.trim(), null, null, null,
                null, "", TicketChange.REFUND_STATUS_NONE, "");
        persistence.create(ticket, change);
        TicketChange saved = changes.findByChangeNo(changeNo).orElse(change);
        process(saved);
        return changes.findByChangeNo(changeNo).orElse(saved);
    }

    public List<ChangeOption> listChangeOptions(String ticketCode, Long userId) {
        Ticket ticket = tickets.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的电子票");
        }
        LocalDateTime now = LocalDateTime.now();
        if (ticket.status() != Ticket.STATUS_VALID || (ticket.changeCount() != null && ticket.changeCount() >= 1)
                || ticket.showTime() == null || !now.isBefore(ticket.showTime().minusHours(2))) {
            return List.of();
        }
        List<ShowTimeDTO> showTimes = RemoteResults.requireSuccess(programClient.listShowTimes(ticket.programId()));
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(
                programClient.listCategories(ticket.programId()));
        List<ChangeOption> options = new ArrayList<>();
        if (showTimes == null || categories == null) {
            return options;
        }
        BigDecimal fromPrice = ticket.price() == null ? ZERO : ticket.price();
        for (ShowTimeDTO show : showTimes) {
            if (!Integer.valueOf(1).equals(show.status())
                    || show.showTime() == null || !show.showTime().isAfter(now)) {
                continue;
            }
            for (TicketCategoryDTO category : categories) {
                if (!Objects.equals(category.showTimeId(), show.id())
                        || !Integer.valueOf(1).equals(category.status())
                        || category.price() == null
                        || (category.remainStock() != null && category.remainStock() <= 0)) {
                    continue;
                }
                if (Objects.equals(show.id(), ticket.showTimeId())
                        && Objects.equals(category.id(), ticket.categoryId())) {
                    continue;
                }
                options.add(new ChangeOption(show.id(), show.showTime(), category.id(), category.name(),
                        category.price(), category.price().subtract(fromPrice)));
            }
        }
        options.sort(Comparator.comparing(ChangeOption::showTime).thenComparing(ChangeOption::categoryId));
        return options;
    }

    public TicketChange getOwnedChange(String changeNo, Long userId) {
        TicketChange change = changes.findByChangeNo(changeNo).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "改签申请不存在"));
        if (!change.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的改签申请");
        }
        return change;
    }

    /** 查询改签补款支付单（含渠道收银台地址），失败时降级为空，不影响改签详情读取 */
    public PayBillDTO queryPayBill(TicketChange change) {
        if (change == null || !StringUtils.hasText(change.payBillNo())) {
            return null;
        }
        try {
            return RemoteResults.requireSuccess(payClient.getByOutOrderNo(change.payBillNo()));
        } catch (RuntimeException e) {
            log.warn("查询改签补款支付单失败 changeNo={} payBillNo={}", change.changeNo(), change.payBillNo(), e);
            return null;
        }
    }

    /** 推进改签任务：处理出票前的目标锁定/待补款创建，或补款确认后的换票收尾 */
    public void process(TicketChange change) {
        if (change == null || change.status() != TicketChange.STATUS_PROCESSING) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        Ticket ticket = tickets.findByTicketCode(change.ticketCode()).orElse(null);
        if (ticket == null) {
            changes.markFailed(change.id(), "电子票不存在，无法完成改签", now);
            log.error("改签失败：电子票不存在 changeNo={} ticketCode={}", change.changeNo(), change.ticketCode());
            return;
        }
        if (change.paidTime() != null) {
            completeFinalize(change, ticket, now);
            return;
        }
        StockDeductResult result;
        try {
            result = RemoteResults.requireSuccess(programClient.deductTicketStock(new TicketStockDeductRequest(
                    change.programId(), change.toCategoryId(), change.toShowTimeId(), 1, change.orderNumber(),
                    "CHD-" + change.changeNo(), seatList(change.toSeatNo()))));
        } catch (BusinessException e) {
            failChange(change, e.getMessage(), now);
            return;
        } catch (RuntimeException e) {
            scheduleRetry(change, "扣减目标场次库存结果待确认：" + e.getMessage(), now);
            return;
        }
        try {
            changes.updateToSeatInfo(change.id(), buildSeatInfo(result, change.toSeatNo()));
        } catch (RuntimeException e) {
            scheduleRetry(change, "保存目标座位信息失败：" + e.getMessage(), now);
            return;
        }
        TicketChange latest = changes.findByChangeNo(change.changeNo()).orElse(change);
        if (latest.priceDiff() != null && latest.priceDiff().signum() > 0) {
            startPendingPay(latest, now);
            return;
        }
        completeFinalize(latest, ticket, now);
    }

    private void startPendingPay(TicketChange change, LocalDateTime now) {
        try {
            PayBillDTO payBill = RemoteResults.requireSuccess(payClient.createChangePayment(new ChangePayCreateCommand(
                    change.orderNumber(), change.changeNo(), change.userId(), change.priceDiff(),
                    change.payChannel(), "改签补差 " + change.orderNumber())));
            if (payBill == null || !StringUtils.hasText(payBill.outOrderNo())
                    || !StringUtils.hasText(payBill.channel())) {
                throw new IllegalStateException("支付服务未返回改签补款支付单");
            }
            LocalDateTime expireAt = now.plusSeconds(Math.max(1L, properties.getChange().getPayTimeoutSeconds()));
            int updated = changes.markPendingPay(change.id(), payBill.channel(), payBill.outOrderNo(),
                    expireAt, now);
            if (updated == 0) {
                log.info("改签待补款状态已被其他请求推进 changeNo={}", change.changeNo());
                return;
            }
            log.info("改签待补款 changeNo={} payBillNo={} channel={} amount={} expireAt={}",
                    change.changeNo(), payBill.outOrderNo(), payBill.channel(), change.priceDiff(), expireAt);
        } catch (BusinessException e) {
            compensateTargetStockAndFail(change, "创建改签补款支付单失败：" + e.getMessage(), now);
        } catch (RuntimeException e) {
            scheduleRetry(change, "创建改签补款支付单待重试：" + e.getMessage(), now);
        }
    }

    /** 轮询待补款改签：支付成功进入换票，超时释放目标库存并撤销；查询异常不误取消 */
    public void pollPendingPay(TicketChange change) {
        if (change == null || change.status() != TicketChange.STATUS_PENDING_PAY) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        PayBillDTO bill = null;
        RuntimeException queryError = null;
        try {
            bill = RemoteResults.requireSuccess(payClient.getByOutOrderNo(change.payBillNo()));
        } catch (RuntimeException e) {
            queryError = e;
        }
        if (queryError == null && bill != null
                && Integer.valueOf(PayStatus.PAID.getCode()).equals(bill.status())) {
            int updated = changes.markPaid(change.id(), now, now);
            if (updated == 0) {
                TicketChange latest = changes.findByChangeNo(change.changeNo()).orElse(change);
                if (latest.status() == TicketChange.STATUS_PROCESSING && latest.paidTime() != null) {
                    process(latest);
                }
                return;
            }
            TicketChange latest = changes.findByChangeNo(change.changeNo()).orElse(change);
            process(latest);
            return;
        }
        if (queryError == null && change.payExpireAt() != null && !now.isBefore(change.payExpireAt())) {
            cancelPendingChange(change, "改签补款超时，改签已取消", now);
            return;
        }
        int retries = change.retryCount() == null ? 0 : change.retryCount();
        if (queryError != null) {
            int nextRetries = retries + 1;
            schedulePendingRetry(change, nextRetries, now.plusSeconds(backoffSeconds(nextRetries)),
                    "查询改签补款状态失败：" + queryError.getMessage());
            log.warn("查询改签补款支付单失败，稍后重试 changeNo={} payBillNo={}",
                    change.changeNo(), change.payBillNo(), queryError);
            return;
        }
        schedulePendingRetry(change, retries, now.plusSeconds(5), "");
    }

    private void cancelPendingChange(TicketChange change, String reason, LocalDateTime now) {
        int retries = change.retryCount() == null ? 0 : change.retryCount();
        try {
            RemoteResults.requireSuccess(programClient.releaseTicketStock(new TicketStockReleaseRequest(
                    change.programId(), change.toCategoryId(), change.toShowTimeId(), 1,
                    change.orderNumber(), "CHDR-" + change.changeNo(), seatList(change.toSeatNo()))));
        } catch (RuntimeException e) {
            int nextRetries = retries + 1;
            schedulePendingRetry(change, nextRetries, now.plusSeconds(backoffSeconds(nextRetries)),
                    "补款超时撤销待释放目标库存：" + e.getMessage());
            log.warn("改签补款超时撤销时释放目标库存失败 changeNo={}", change.changeNo(), e);
            return;
        }
        try {
            persistence.cancelPending(change, reason, now);
            log.info("改签补款超时已撤销并恢复电子票 changeNo={}", change.changeNo());
        } catch (RuntimeException e) {
            int nextRetries = retries + 1;
            schedulePendingRetry(change, nextRetries, now.plusSeconds(backoffSeconds(nextRetries)),
                    "改签取消失败待重试：" + e.getMessage());
            log.warn("改签补款超时取消失败 changeNo={}", change.changeNo(), e);
        }
    }

    /**
     * 推进退差子流程与迟到支付退款：改签状态已是成功/失败终态，
     * 这里只维护独立可重试的退款子流程，不改变改签结果。
     */
    public void processRefund(TicketChange change) {
        if (change == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (change.status() == TicketChange.STATUS_SUCCESS
                && change.priceDiff() != null && change.priceDiff().signum() < 0) {
            if (change.refundStatus() == TicketChange.REFUND_STATUS_NONE) {
                initiateRefund(change, TicketChange.REFUND_PURPOSE_CHANGE_REFUND, now);
                change = changes.findByChangeNo(change.changeNo()).orElse(change);
            }
            if (change.refundStatus() == TicketChange.REFUND_STATUS_PROCESSING) {
                executeRefund(change, now);
            }
            return;
        }
        if (change.status() == TicketChange.STATUS_FAILED && StringUtils.hasText(change.payBillNo())) {
            if (change.refundStatus() == TicketChange.REFUND_STATUS_NONE) {
                int retries = change.retryCount() == null ? 0 : change.retryCount();
                try {
                    PayBillDTO bill = RemoteResults.requireSuccess(
                            payClient.getByOutOrderNo(change.payBillNo()));
                    if (bill != null && Integer.valueOf(PayStatus.PAID.getCode()).equals(bill.status())) {
                        initiateRefund(change, TicketChange.REFUND_PURPOSE_LATE_PAYMENT, now);
                        change = changes.findByChangeNo(change.changeNo()).orElse(change);
                    } else {
                        int nextRetries = retries + 1;
                        changes.scheduleLateCheck(change.id(), nextRetries,
                                now.plusSeconds(backoffSeconds(nextRetries)));
                        return;
                    }
                } catch (RuntimeException e) {
                    int nextRetries = retries + 1;
                    changes.scheduleLateCheck(change.id(), nextRetries,
                            now.plusSeconds(backoffSeconds(nextRetries)));
                    log.warn("查询迟到改签补款支付结果失败 changeNo={} payBillNo={}",
                            change.changeNo(), change.payBillNo(), e);
                    return;
                }
            }
            if (change.refundStatus() == TicketChange.REFUND_STATUS_PROCESSING) {
                executeRefund(change, now);
            }
        }
    }

    private void initiateRefund(TicketChange change, String purpose, LocalDateTime now) {
        String refundRequestNo = nextChangeRefundNo(change);
        int updated = changes.markRefundInitiated(change.id(), refundRequestNo, purpose, now);
        if (updated > 0) {
            log.info("已创建改签退款申请 changeNo={} refundRequestNo={} purpose={}",
                    change.changeNo(), refundRequestNo, purpose);
        }
    }

    private void executeRefund(TicketChange change, LocalDateTime now) {
        boolean changeRefund = TicketChange.REFUND_PURPOSE_CHANGE_REFUND.equals(change.refundPurpose());
        if (change.priceDiff() == null || change.priceDiff().signum() == 0) {
            failRefund(change, "改签退款金额不合法", ZERO, now);
            return;
        }
        BigDecimal amount = changeRefund ? change.priceDiff().abs() : change.priceDiff();
        if (amount == null || amount.signum() <= 0) {
            failRefund(change, "改签退款金额不合法", BigDecimal.ZERO, now);
            return;
        }
        String reason = changeRefund ? "改签票档降级退还差价" : "改签补款超时后迟到支付自动退款";
        RefundCommand command = new RefundCommand(change.orderNumber(), amount, reason,
                change.refundRequestNo(), change.refundPurpose(), change.changeNo());
        RefundBillDTO bill;
        try {
            bill = RemoteResults.requireSuccess(payClient.refund(command));
        } catch (RuntimeException e) {
            int retries = (change.retryCount() == null ? 0 : change.retryCount()) + 1;
            changes.markRefundRetry(change.id(), retries, now.plusSeconds(backoffSeconds(retries)),
                    "改签退款结果待确认：" + e.getMessage());
            log.warn("改签退款结果待确认 changeNo={} refundRequestNo={}",
                    change.changeNo(), change.refundRequestNo(), e);
            return;
        }
        if (bill == null) {
            int retries = (change.retryCount() == null ? 0 : change.retryCount()) + 1;
            changes.markRefundRetry(change.id(), retries, now.plusSeconds(backoffSeconds(retries)),
                    "支付服务未返回退款单");
            return;
        }
        if (Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(bill.status())) {
            try {
                if (changeRefund) {
                    persistence.completeChangeRefund(change, amount, now);
                } else {
                    persistence.completeLateRefund(change, now);
                }
                log.info("改签退款成功 changeNo={} purpose={} refundRequestNo={} amount={}",
                        change.changeNo(), change.refundPurpose(), change.refundRequestNo(), amount);
            } catch (RuntimeException e) {
                int retries = (change.retryCount() == null ? 0 : change.retryCount()) + 1;
                changes.markRefundRetry(change.id(), retries, now.plusSeconds(backoffSeconds(retries)),
                        "改签退款结果落库失败：" + e.getMessage());
                log.warn("改签退款结果落库失败 changeNo={}", change.changeNo(), e);
            }
            return;
        }
        if (Integer.valueOf(RefundBillDTO.STATUS_FAILED).equals(bill.status())) {
            String failReason = StringUtils.hasText(bill.failReason())
                    ? bill.failReason() : "支付渠道退款失败";
            BigDecimal successAmount = bill.successAmount() == null ? ZERO : bill.successAmount();
            String detail = successAmount.signum() > 0
                    ? failReason + "（已成功退回 " + successAmount.toPlainString() + " 元，需人工核对）"
                    : failReason;
            failRefund(change, detail, successAmount, now);
            return;
        }
        int retries = change.retryCount() == null ? 0 : change.retryCount();
        changes.markRefundRetry(change.id(), retries, now.plusSeconds(10), "支付服务退款处理中");
    }

    private void failRefund(TicketChange change, String reason, BigDecimal successAmount, LocalDateTime now) {
        try {
            if (TicketChange.REFUND_PURPOSE_CHANGE_REFUND.equals(change.refundPurpose())) {
                persistence.failChangeRefund(change, successAmount, reason, now);
            } else if (changes.markRefundFailed(change.id(), reason) == 0) {
                log.debug("改签退款失败状态已被其他任务更新 changeNo={}", change.changeNo());
            }
            log.error("改签退款明确失败，不自动重复退款，需人工处理 changeNo={} purpose={} refundRequestNo={} reason={} successAmount={}",
                    change.changeNo(), change.refundPurpose(), change.refundRequestNo(), reason, successAmount);
        } catch (RuntimeException e) {
            int retries = (change.retryCount() == null ? 0 : change.retryCount()) + 1;
            changes.markRefundRetry(change.id(), retries, now.plusSeconds(backoffSeconds(retries)),
                    "改签退款失败状态落库失败：" + e.getMessage());
            log.error("改签退款失败状态落库失败 changeNo={}", change.changeNo(), e);
        }
    }

    private void completeFinalize(TicketChange change, Ticket ticket, LocalDateTime now) {
        boolean hasSupplement = change.priceDiff() != null && change.priceDiff().signum() > 0;
        try {
            quotaReservationService.migrateForChange(change.orderNumber(), ticket.ticketUserId(),
                    change.fromShowTimeId(), change.toShowTimeId(),
                    properties.getQuota().getMaxPerAccount(), properties.getQuota().getMaxPerId());
        } catch (BusinessException e) {
            if (hasSupplement) {
                scheduleRetry(change, "补款已成功但迁移限购额度失败：" + e.getMessage(), now);
            } else {
                compensateTargetStockAndFail(change, "迁移限购额度失败：" + e.getMessage(), now);
            }
            return;
        } catch (RuntimeException e) {
            scheduleRetry(change, "迁移限购额度失败：" + e.getMessage(), now);
            return;
        }
        try {
            RemoteResults.requireSuccess(programClient.releaseTicketStock(new TicketStockReleaseRequest(
                    change.programId(), change.fromCategoryId(), change.fromShowTimeId(), 1,
                    change.orderNumber(), "CHR-" + change.changeNo(), seatList(change.fromSeatNo()))));
        } catch (RuntimeException e) {
            scheduleRetry(change, "释放原场次库存失败：" + e.getMessage(), now);
            return;
        }
        try {
            Ticket changedTicket = ticket.afterChange(change.toShowTimeId(), change.toShowTime(),
                    change.toCategoryId(), change.toCategoryName(), change.toSeatNo(), change.toSeatInfo(),
                    change.toPrice());
            BigDecimal supplement = hasSupplement ? change.priceDiff() : ZERO;
            persistence.complete(change, changedTicket, now, supplement);
            log.info("改签成功 changeNo={} ticketCode={} toShowTime={} price={}",
                    change.changeNo(), change.ticketCode(), change.toShowTime(), change.toPrice());
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签票面落库失败：" + e.getMessage(), now);
            return;
        }
        if (change.priceDiff() != null && change.priceDiff().signum() < 0) {
            try {
                TicketChange success = changes.findByChangeNo(change.changeNo()).orElse(change);
                processRefund(success);
            } catch (RuntimeException e) {
                log.warn("改签成功但退差子流程暂未推进，等待重试 changeNo={}", change.changeNo(), e);
            }
        }
    }

    private void failChange(TicketChange change, String reason, LocalDateTime now) {
        try {
            persistence.fail(change, reason, now);
            log.info("改签未成行，已恢复电子票可入场 changeNo={} reason={}", change.changeNo(), reason);
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签失败状态落库失败：" + reason, now);
        }
    }

    private void compensateTargetStockAndFail(TicketChange change, String reason, LocalDateTime now) {
        try {
            RemoteResults.requireSuccess(programClient.releaseTicketStock(new TicketStockReleaseRequest(
                    change.programId(), change.toCategoryId(), change.toShowTimeId(), 1,
                    change.orderNumber(), "CHDR-" + change.changeNo(), seatList(change.toSeatNo()))));
            failChange(change, reason, now);
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签失败且退回目标场次库存失败：" + e.getMessage(), now);
        }
    }

    private void scheduleRetry(TicketChange change, String reason, LocalDateTime now) {
        int retries = (change.retryCount() == null ? 0 : change.retryCount()) + 1;
        long delaySeconds = backoffSeconds(retries);
        changes.markRetry(change.id(), retries, now.plusSeconds(delaySeconds), reason);
        log.warn("改签待重试 changeNo={} retry={} delay={}s reason={}", change.changeNo(), retries,
                delaySeconds, reason);
    }

    private void schedulePendingRetry(TicketChange change, int retries, LocalDateTime nextAttemptAt,
                                      String reason) {
        changes.markPendingRetry(change.id(), retries, nextAttemptAt, reason);
    }

    private long backoffSeconds(int retries) {
        return Math.min(300L, 5L * Math.max(1, Math.min(retries, 60)));
    }

    private TicketCategoryDTO resolveTargetCategory(Ticket ticket, Long toShowTimeId, Long toCategoryId,
                                                    List<TicketCategoryDTO> categories) {
        if (categories == null) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "目标场次没有可售票档");
        }
        if (toCategoryId != null) {
            return categories.stream().
                    filter(category -> Objects.equals(category.id(), toCategoryId)).
                    filter(category -> Objects.equals(category.showTimeId(), toShowTimeId)).
                    findFirst().
                    orElseThrow(() -> new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                            "目标票档不存在或不属于目标场次"));
        }
        // 旧客户端只传目标场次：优先匹配同名同价票档，保持旧接口兼容
        return categories.stream().
                filter(category -> Objects.equals(category.showTimeId(), toShowTimeId)).
                filter(category -> Objects.equals(category.name(), ticket.categoryName())).
                filter(category -> category.price() != null && ticket.price() != null
                        && category.price().compareTo(ticket.price()) == 0).
                findFirst().
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                        "目标场次没有可改签的同价票档，请选择目标票档"));
    }

    private void validateTargetCategory(Ticket ticket, Long toShowTimeId, TicketCategoryDTO category) {
        if (category == null || !Integer.valueOf(1).equals(category.status()) || category.price() == null) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "目标票档不存在或已停售");
        }
        if (category.remainStock() != null && category.remainStock() <= 0) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "目标票档已售罄");
        }
        if (Objects.equals(toShowTimeId, ticket.showTimeId())
                && Objects.equals(category.id(), ticket.categoryId())) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    "改签需要选择不同的场次或票档");
        }
    }

    private BigDecimal requireTicketPrice(Ticket ticket) {
        if (ticket.price() == null || ticket.price().signum() < 0) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "电子票缺少有效票价，无法改签");
        }
        return ticket.price();
    }

    private String buildSeatInfo(StockDeductResult result, String targetSeatNo) {
        List<SeatDTO> seats = result == null ? null : result.seats();
        if (seats != null && !seats.isEmpty()) {
            SeatDTO seat = seats.getFirst();
            return String.format("%s-%02d排-%02d座", seat.area(), seat.rowNo(), seat.colNo());
        }
        return StringUtils.hasText(targetSeatNo) ? "座位 " + targetSeatNo : "未指定座位";
    }

    private List<String> normalizeSeats(List<String> toSeatNos, String currentSeatNo) {
        List<String> requested = toSeatNos == null ? List.of() : toSeatNos.stream().
                filter(Objects::nonNull).
                map(String::trim).
                filter(value -> !value.isEmpty()).
                distinct().
                toList();
        int rawSize = toSeatNos == null ? 0 : toSeatNos.size();
        if (StringUtils.hasText(currentSeatNo)) {
            if (requested.size() != 1 || requested.size() != rawSize) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "有座票改签必须且只能选择一个目标座位");
            }
            return requested;
        }
        if (!requested.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "无座票改签不能选择座位");
        }
        return List.of();
    }

    private List<String> seatList(String seatNo) {
        return StringUtils.hasText(seatNo) ? List.of(seatNo) : List.of();
    }

    private String nextChangeNo(Ticket ticket) {
        String random = UUID.randomUUID().toString().replace("-", "").
                substring(0, 6).toUpperCase(Locale.ROOT);
        return "CHG" + ticket.ticketCode() + "-" + random;
    }

    private String nextChangeRefundNo(TicketChange change) {
        String orderNumber = change.orderNumber();
        String gene = orderNumber.length() <= 4 ? orderNumber
                : orderNumber.substring(orderNumber.length() - 4);
        return "CHR" + change.changeNo() + "-" + gene;
    }

    public record ChangeOption(Long showTimeId, LocalDateTime showTime, Long categoryId,
                               String categoryName, BigDecimal price, BigDecimal priceDiff) {
    }
}
