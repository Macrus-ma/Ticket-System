package com.ticket.trade.service.impl.ticket;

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
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.config.ticket.TicketProperties;
import com.ticket.trade.dto.order.OrderChangeLedgerCommand;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.rule.ticket.TicketChangePolicy;
import com.ticket.trade.service.order.OrderRefundService;
import com.ticket.trade.service.ticket.TicketChangeService;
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
import java.util.function.Supplier;

/**
 * 改签编排：同节目内任意票档/场次可改，每票一次，开演前 2 小时截止，只结算票价差。
 * 提交时先锁定目标库存/座位，按服务端票价生成差额结算单；补款进入待补款由定时任务轮询支付单，
 * 补款成功/无差额完成换票，补款超时撤销；退差与迟到支付退款走独立可重试子流程。
 */
@Service
@RequiredArgsConstructor
public class TicketChangeServiceImpl implements TicketChangeService {

    private static final Logger log = LoggerFactory.getLogger(TicketChangeServiceImpl.class);
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final TicketRepository ticketRepository;
    private final TicketChangeRepository ticketChangeRepository;
    private final TicketChangePersistenceService ticketChangePersistenceService;
    private final ProgramClient programClient;
    private final QuotaReservationService quotaReservationService;
    private final TicketProperties properties;
    private final PayClient payClient;
    private final OrderRefundService orderRefundService;

    @Override
    public TicketChange requestChange(String ticketCode, Long userId, Long toShowTimeId, Long toCategoryId,
                                      List<String> toSeatNos, String channel) {
        Ticket ticket = ticketRepository.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权改签他人的电子票");
        }
        if (ticket.getStatus() == Ticket.STATUS_CHANGING) {
            return ticketChangeRepository.findLatestByTicketId(ticket.getId()).
                    orElseThrow(() -> new BusinessException(ResultCode.TICKET_STATUS_INVALID, "改签处理中，请稍后查询"));
        }

        LocalDateTime now = LocalDateTime.now();
        TicketChangePolicy.rejectionReason(ticket, now).ifPresent(this::rejectChange);
        if (toShowTimeId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请选择改签目标场次");
        }
        List<String> targetSeats = normalizeSeats(toSeatNos, ticket.getSeatNo());
        List<ShowTimeDTO> showTimes = RemoteResults.requireSuccess(programClient.listShowTimes(ticket.getProgramId()));
        ShowTimeDTO targetShow = showTimes == null ? null : showTimes.stream().
                filter(show -> Objects.equals(show.id(), toShowTimeId)).
                findFirst().
                orElse(null);
        if (!TicketChangePolicy.isAvailable(targetShow, now)) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "目标场次不存在或已停售");
        }
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(
                programClient.listCategories(ticket.getProgramId()));
        TicketCategoryDTO targetCategory = resolveTargetCategory(ticket, toShowTimeId, toCategoryId, categories);
        TicketChangePolicy.targetRejectionReason(ticket, toShowTimeId, targetCategory).
                ifPresent(this::rejectChange);

        BigDecimal fromPrice = requireTicketPrice(ticket);
        quotaReservationService.checkChangeQuota(ticket.getOrderNumber(), ticket.getTicketUserId(), toShowTimeId,
                properties.getQuota().getMaxPerAccount(), properties.getQuota().getMaxPerId());
        String changeNo = nextChangeNo(ticket);
        TicketChange change = buildChange(ticket, changeNo, targetShow, targetCategory, targetSeats, channel,
                fromPrice);
        ticketChangePersistenceService.create(ticket, change);
        TicketChange saved = ticketChangeRepository.findByChangeNo(changeNo).orElse(change);
        process(saved);
        return ticketChangeRepository.findByChangeNo(changeNo).orElse(saved);
    }

    private TicketChange buildChange(Ticket ticket, String changeNo, ShowTimeDTO targetShow,
                                     TicketCategoryDTO targetCategory, List<String> targetSeats, String channel,
                                     BigDecimal fromPrice) {
        return TicketChange.builder().
                changeNo(changeNo).
                ticketId(ticket.getId()).
                ticketCode(ticket.getTicketCode()).
                orderNumber(ticket.getOrderNumber()).
                userId(ticket.getUserId()).
                programId(ticket.getProgramId()).
                fromShowTimeId(ticket.getShowTimeId()).
                toShowTimeId(targetShow.id()).
                fromCategoryId(ticket.getCategoryId()).
                toCategoryId(targetCategory.id()).
                fromCategoryName(ticket.getCategoryName()).
                toCategoryName(targetCategory.name()).
                fromShowTime(ticket.getShowTime()).
                toShowTime(targetShow.showTime()).
                fromSeatNo(ticket.getSeatNo()).
                toSeatNo(targetSeats.isEmpty() ? null : targetSeats.getFirst()).
                fromSeatInfo(ticket.getSeatInfo()).
                toSeatInfo(targetSeats.isEmpty() ? "未指定座位" : "改签座位待确认").
                status(TicketChange.STATUS_PROCESSING).
                fromPrice(fromPrice).
                toPrice(targetCategory.price()).
                priceDiff(targetCategory.price().subtract(fromPrice)).
                payChannel(channel == null ? "" : channel.trim()).
                build();
    }

    @Override
    public List<ChangeOption> listChangeOptions(String ticketCode, Long userId) {
        Ticket ticket = ticketRepository.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的电子票");
        }
        LocalDateTime now = LocalDateTime.now();
        if (TicketChangePolicy.rejectionReason(ticket, now).isPresent()) {
            return List.of();
        }
        List<ShowTimeDTO> showTimes = RemoteResults.requireSuccess(programClient.listShowTimes(ticket.getProgramId()));
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(
                programClient.listCategories(ticket.getProgramId()));
        List<ChangeOption> options = new ArrayList<>();
        if (showTimes == null || categories == null) {
            return options;
        }
        BigDecimal fromPrice = ticket.getPrice() == null ? ZERO : ticket.getPrice();
        for (ShowTimeDTO show : showTimes) {
            if (!TicketChangePolicy.isAvailable(show, now)) {
                continue;
            }
            for (TicketCategoryDTO category : categories) {
                if (!Objects.equals(category.showTimeId(), show.id())
                        || TicketChangePolicy.targetRejectionReason(ticket, show.id(), category).isPresent()) {
                    continue;
                }
                options.add(new ChangeOption(show.id(), show.showTime(), category.id(), category.name(),
                        category.price(), category.price().subtract(fromPrice)));
            }
        }
        options.sort(Comparator.comparing(ChangeOption::showTime).thenComparing(ChangeOption::categoryId));
        return options;
    }

    @Override
    public TicketChange getOwnedChange(String changeNo, Long userId) {
        TicketChange change = ticketChangeRepository.findByChangeNo(changeNo).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "改签申请不存在"));
        if (!change.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的改签申请");
        }
        return change;
    }

    /** 查询改签补款支付单（含渠道收银台地址），失败时降级为空，不影响改签详情读取 */
    @Override
    public PayBillDTO queryPayBill(TicketChange change) {
        if (change == null || !StringUtils.hasText(change.getPayBillNo())) {
            return null;
        }
        RemoteCall<PayBillDTO> call = remote(() -> payClient.getByOutOrderNo(change.getPayBillNo()));
        if (!call.succeeded()) {
            log.warn("查询改签补款支付单失败 changeNo={} payBillNo={}", change.getChangeNo(), change.getPayBillNo(),
                    call.error());
            return null;
        }
        return call.value();
    }

    /** 推进改签任务：处理出票前的目标锁定/待补款创建，或补款确认后的换票收尾 */
    @Override
    public void process(TicketChange change) {
        if (change == null || change.getStatus() != TicketChange.STATUS_PROCESSING) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        Ticket ticket = ticketRepository.findByTicketCode(change.getTicketCode()).orElse(null);
        if (ticket == null) {
            ticketChangeRepository.markFailed(change.getId(), "电子票不存在，无法完成改签", now);
            log.error("改签失败：电子票不存在 changeNo={} ticketCode={}", change.getChangeNo(), change.getTicketCode());
            return;
        }
        if (change.getPaidTime() != null) {
            completeFinalize(change, ticket, now);
            return;
        }
        RemoteCall<StockDeductResult> stock = remote(() -> programClient.deductTicketStock(
                new TicketStockDeductRequest(
                    change.getProgramId(), change.getToCategoryId(), change.getToShowTimeId(), 1, change.getOrderNumber(),
                    "CHD-" + change.getChangeNo(), seatList(change.getToSeatNo()))));
        if (stock.businessRejected()) {
            failChange(change, stock.errorMessage(), now);
            return;
        }
        if (!stock.succeeded()) {
            scheduleRetry(change, "扣减目标场次库存结果待确认：" + stock.errorMessage(), now);
            return;
        }
        StockDeductResult result = stock.value();
        try {
            ticketChangeRepository.updateToSeatInfo(change.getId(), buildSeatInfo(result, change.getToSeatNo()));
        } catch (RuntimeException e) {
            scheduleRetry(change, "保存目标座位信息失败：" + e.getMessage(), now);
            return;
        }
        TicketChange latest = reload(change);
        if (hasSupplement(latest)) {
            startPendingPay(latest, now);
        } else {
            completeFinalize(latest, ticket, now);
        }
    }

    private void startPendingPay(TicketChange change, LocalDateTime now) {
        RemoteCall<PayBillDTO> call = remote(() -> payClient.createChangePayment(new ChangePayCreateCommand(
                change.getOrderNumber(), change.getChangeNo(), change.getUserId(), change.getPriceDiff(),
                change.getPayChannel(), "改签补差 " + change.getOrderNumber())));
        if (call.businessRejected()) {
            compensateTargetStockAndFail(change, "创建改签补款支付单失败：" + call.errorMessage(), now);
            return;
        }
        if (!call.succeeded()) {
            scheduleRetry(change, "创建改签补款支付单待重试：" + call.errorMessage(), now);
            return;
        }
        PayBillDTO payBill = call.value();
        if (payBill == null || !StringUtils.hasText(payBill.outOrderNo())
                || !StringUtils.hasText(payBill.channel())) {
            scheduleRetry(change, "创建改签补款支付单待重试：支付服务未返回改签补款支付单", now);
            return;
        }
        try {
            LocalDateTime expireAt = now.plusSeconds(Math.max(1L, properties.getChange().getPayTimeoutSeconds()));
            int updated = ticketChangeRepository.markPendingPay(change.getId(), payBill.channel(), payBill.outOrderNo(),
                    expireAt, now);
            if (updated == 0) {
                log.info("改签待补款状态已被其他请求推进 changeNo={}", change.getChangeNo());
                return;
            }
            log.info("改签待补款 changeNo={} payBillNo={} channel={} amount={} expireAt={}",
                    change.getChangeNo(), payBill.outOrderNo(), payBill.channel(), change.getPriceDiff(), expireAt);
        } catch (BusinessException e) {
            compensateTargetStockAndFail(change, "创建改签补款支付单失败：" + e.getMessage(), now);
        } catch (RuntimeException e) {
            scheduleRetry(change, "创建改签补款支付单待重试：" + e.getMessage(), now);
        }
    }

    /** 轮询待补款改签：支付成功进入换票，超时释放目标库存并撤销；查询异常不误取消 */
    @Override
    public void pollPendingPay(TicketChange change) {
        if (change == null || change.getStatus() != TicketChange.STATUS_PENDING_PAY) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        RemoteCall<PayBillDTO> query = remote(() -> payClient.getByOutOrderNo(change.getPayBillNo()));
        PayBillDTO bill = query.value();
        RuntimeException queryError = query.error();
        if (queryError == null && bill != null
                && Integer.valueOf(PayStatus.PAID.getCode()).equals(bill.status())) {
            int updated = ticketChangeRepository.markPaid(change.getId(), now, now);
            if (updated == 0) {
                TicketChange latest = reload(change);
                if (latest.getStatus() == TicketChange.STATUS_PROCESSING && latest.getPaidTime() != null) {
                    process(latest);
                }
                return;
            }
            TicketChange latest = reload(change);
            process(latest);
            return;
        }
        if (queryError == null && change.getPayExpireAt() != null && !now.isBefore(change.getPayExpireAt())) {
            cancelPendingChange(change, "改签补款超时，改签已取消", now);
            return;
        }
        if (queryError != null) {
            scheduleNextPendingRetry(change, "查询改签补款状态失败：" + queryError.getMessage(), now);
            log.warn("查询改签补款支付单失败，稍后重试 changeNo={} payBillNo={}",
                    change.getChangeNo(), change.getPayBillNo(), queryError);
            return;
        }
        schedulePendingRetry(change, retryCount(change), now.plusSeconds(5), "");
    }

    private void cancelPendingChange(TicketChange change, String reason, LocalDateTime now) {
        RemoteCall<Void> release = remote(() -> programClient.releaseTicketStock(new TicketStockReleaseRequest(
                change.getProgramId(), change.getToCategoryId(), change.getToShowTimeId(), 1,
                change.getOrderNumber(), "CHDR-" + change.getChangeNo(), seatList(change.getToSeatNo()))));
        if (!release.succeeded()) {
            scheduleNextPendingRetry(change, "补款超时撤销待释放目标库存：" + release.errorMessage(), now);
            log.warn("改签补款超时撤销时释放目标库存失败 changeNo={}", change.getChangeNo(), release.error());
            return;
        }
        try {
            ticketChangePersistenceService.cancelPending(change, reason, now);
            log.info("改签补款超时已撤销并恢复电子票 changeNo={}", change.getChangeNo());
        } catch (RuntimeException e) {
            scheduleNextPendingRetry(change, "改签取消失败待重试：" + e.getMessage(), now);
            log.warn("改签补款超时取消失败 changeNo={}", change.getChangeNo(), e);
        }
    }
    /**
     * 推进退差子流程与迟到支付退款：改签状态已是成功/失败终态，
     * 这里只维护独立可重试的退款子流程，不改变改签结果。
     */
    @Override
    public void processRefund(TicketChange change) {
        if (change == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (change.getStatus() == TicketChange.STATUS_SUCCESS) {
            processChangeRefund(change, now);
            return;
        }
        if (change.getStatus() == TicketChange.STATUS_FAILED) {
            processLatePaymentRefund(change, now);
        }
    }

    private void processChangeRefund(TicketChange change, LocalDateTime now) {
        if (change.getPriceDiff() == null || change.getPriceDiff().signum() >= 0) {
            return;
        }
        if (change.getRefundStatus() == TicketChange.REFUND_STATUS_NONE) {
            initiateRefund(change, TicketChange.REFUND_PURPOSE_CHANGE_REFUND, now);
            change = reload(change);
        }
        if (change.getRefundStatus() == TicketChange.REFUND_STATUS_PROCESSING) {
            executeRefund(change, now);
        }
    }

    private void processLatePaymentRefund(TicketChange change, LocalDateTime now) {
        if (!StringUtils.hasText(change.getPayBillNo())) {
            return;
        }
        if (change.getRefundStatus() == TicketChange.REFUND_STATUS_NONE) {
            String payBillNo = change.getPayBillNo();
            RemoteCall<PayBillDTO> query = remote(() -> payClient.getByOutOrderNo(payBillNo));
            if (!query.succeeded()) {
                scheduleLateCheck(change, now);
                log.warn("查询迟到改签补款支付结果失败 changeNo={} payBillNo={}",
                        change.getChangeNo(), change.getPayBillNo(), query.error());
                return;
            }
            PayBillDTO bill = query.value();
            try {
                if (bill == null || !Integer.valueOf(PayStatus.PAID.getCode()).equals(bill.status())) {
                    scheduleLateCheck(change, now);
                    return;
                }
                initiateRefund(change, TicketChange.REFUND_PURPOSE_LATE_PAYMENT, now);
                change = reload(change);
            } catch (RuntimeException e) {
                scheduleLateCheck(change, now);
                log.warn("查询迟到改签补款支付结果失败 changeNo={} payBillNo={}",
                        change.getChangeNo(), change.getPayBillNo(), e);
                return;
            }
        }
        if (change.getRefundStatus() == TicketChange.REFUND_STATUS_PROCESSING) {
            executeRefund(change, now);
        }
    }

    private void scheduleLateCheck(TicketChange change, LocalDateTime now) {
        int nextRetries = nextRetryCount(change);
        ticketChangeRepository.scheduleLateCheck(change.getId(), nextRetries, now.plusSeconds(backoffSeconds(nextRetries)));
    }

    private void initiateRefund(TicketChange change, String purpose, LocalDateTime now) {
        String refundRequestNo = nextChangeRefundNo(change);
        int updated = ticketChangeRepository.markRefundInitiated(change.getId(), refundRequestNo, purpose, now);
        if (updated > 0) {
            log.info("已创建改签退款申请 changeNo={} refundRequestNo={} purpose={}",
                    change.getChangeNo(), refundRequestNo, purpose);
        }
    }

    private void executeRefund(TicketChange change, LocalDateTime now) {
        boolean changeRefund = TicketChange.REFUND_PURPOSE_CHANGE_REFUND.equals(change.getRefundPurpose());
        if (change.getPriceDiff() == null || change.getPriceDiff().signum() == 0) {
            failRefund(change, "改签退款金额不合法", ZERO, now);
            return;
        }
        BigDecimal amount = changeRefund ? change.getPriceDiff().abs() : change.getPriceDiff();
        if (amount == null || amount.signum() <= 0) {
            failRefund(change, "改签退款金额不合法", BigDecimal.ZERO, now);
            return;
        }
        String reason = changeRefund ? "改签票档降级退还差价" : "改签补款超时后迟到支付自动退款";
        RefundCommand command = new RefundCommand(change.getOrderNumber(), amount, reason,
                change.getRefundRequestNo(), change.getRefundPurpose(), change.getChangeNo());
        RemoteCall<RefundBillDTO> result = remote(() -> payClient.refund(command));
        if (!result.succeeded()) {
            markRefundRetry(change, "改签退款结果待确认：" + result.errorMessage(), now);
            log.warn("改签退款结果待确认 changeNo={} refundRequestNo={}",
                    change.getChangeNo(), change.getRefundRequestNo(), result.error());
            return;
        }
        RefundBillDTO bill = result.value();
        if (bill == null) {
            markRefundRetry(change, "支付服务未返回退款单", now);
            return;
        }
        if (Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(bill.status())) {
            try {
                if (changeRefund) {
                    recordChangeRefund(change, amount, now);
                    ticketChangePersistenceService.completeChangeRefund(change);
                } else {
                    ticketChangePersistenceService.completeLateRefund(change, now);
                }
                log.info("改签退款成功 changeNo={} purpose={} refundRequestNo={} amount={}",
                        change.getChangeNo(), change.getRefundPurpose(), change.getRefundRequestNo(), amount);
            } catch (RuntimeException e) {
                markRefundRetry(change, "改签退款结果落库失败：" + e.getMessage(), now);
                log.warn("改签退款结果落库失败 changeNo={}", change.getChangeNo(), e);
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
        ticketChangeRepository.markRefundRetry(change.getId(), retryCount(change), now.plusSeconds(10), "支付服务退款处理中");
    }

    private void recordChangeRefund(TicketChange change, BigDecimal amount, LocalDateTime now) {
        orderRefundService.applyChangeRefund(new OrderChangeLedgerCommand(change.getOrderNumber(),
                change.getRefundRequestNo(), change.getTicketId(), change.getTicketCode(), amount, now));
    }

    private void failRefund(TicketChange change, String reason, BigDecimal successAmount, LocalDateTime now) {
        try {
            if (TicketChange.REFUND_PURPOSE_CHANGE_REFUND.equals(change.getRefundPurpose())) {
                if (successAmount.signum() > 0) {
                    recordChangeRefund(change, successAmount, now);
                }
                ticketChangePersistenceService.failChangeRefund(change, reason);
            } else if (ticketChangeRepository.markRefundFailed(change.getId(), reason) == 0) {
                log.debug("改签退款失败状态已被其他任务更新 changeNo={}", change.getChangeNo());
            }
            log.error("改签退款明确失败，不自动重复退款，需人工处理 changeNo={} purpose={} refundRequestNo={} reason={} successAmount={}",
                    change.getChangeNo(), change.getRefundPurpose(), change.getRefundRequestNo(), reason, successAmount);
        } catch (RuntimeException e) {
            markRefundRetry(change, "改签退款失败状态落库失败：" + e.getMessage(), now);
            log.error("改签退款失败状态落库失败 changeNo={}", change.getChangeNo(), e);
        }
    }

    private void completeFinalize(TicketChange change, Ticket ticket, LocalDateTime now) {
        boolean hasSupplement = hasSupplement(change);
        if (!migrateQuota(change, ticket, hasSupplement, now)) {
            return;
        }
        RemoteCall<Void> release = remote(() -> programClient.releaseTicketStock(new TicketStockReleaseRequest(
                change.getProgramId(), change.getFromCategoryId(), change.getFromShowTimeId(), 1,
                change.getOrderNumber(), "CHR-" + change.getChangeNo(), seatList(change.getFromSeatNo()))));
        if (!release.succeeded()) {
            scheduleRetry(change, "释放原场次库存失败：" + release.errorMessage(), now);
            return;
        }
        try {
            Ticket changedTicket = buildChangedTicket(ticket, change);
            // 台账提交后进程中断时，原改签任务仍在处理中，按 changeNo 重放不会重复累加。
            if (hasSupplement) {
                orderRefundService.applyChangeSupplement(new OrderChangeLedgerCommand(change.getOrderNumber(),
                        change.getChangeNo(), change.getTicketId(), change.getTicketCode(), change.getPriceDiff(), now));
            }
            ticketChangePersistenceService.complete(change, changedTicket, now);
            log.info("改签成功 changeNo={} ticketCode={} toShowTime={} price={}",
                    change.getChangeNo(), change.getTicketCode(), change.getToShowTime(), change.getToPrice());
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签票面落库失败：" + e.getMessage(), now);
            return;
        }
        if (change.getPriceDiff() != null && change.getPriceDiff().signum() < 0) {
            try {
                processRefund(reload(change));
            } catch (RuntimeException e) {
                log.warn("改签成功但退差子流程暂未推进，等待重试 changeNo={}", change.getChangeNo(), e);
            }
        }
    }

    private boolean migrateQuota(TicketChange change, Ticket ticket, boolean hasSupplement, LocalDateTime now) {
        try {
            quotaReservationService.migrateForChange(change.getOrderNumber(), ticket.getTicketUserId(),
                    change.getFromShowTimeId(), change.getToShowTimeId(),
                    properties.getQuota().getMaxPerAccount(), properties.getQuota().getMaxPerId());
        } catch (BusinessException e) {
            if (hasSupplement) {
                scheduleRetry(change, "补款已成功但迁移限购额度失败：" + e.getMessage(), now);
            } else {
                compensateTargetStockAndFail(change, "迁移限购额度失败：" + e.getMessage(), now);
            }
            return false;
        } catch (RuntimeException e) {
            scheduleRetry(change, "迁移限购额度失败：" + e.getMessage(), now);
            return false;
        }
        return true;
    }

    private void failChange(TicketChange change, String reason, LocalDateTime now) {
        try {
            ticketChangePersistenceService.fail(change, reason, now);
            log.info("改签未成行，已恢复电子票可入场 changeNo={} reason={}", change.getChangeNo(), reason);
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签失败状态落库失败：" + reason, now);
        }
    }

    private void compensateTargetStockAndFail(TicketChange change, String reason, LocalDateTime now) {
        RemoteCall<Void> release = remote(() -> programClient.releaseTicketStock(new TicketStockReleaseRequest(
                change.getProgramId(), change.getToCategoryId(), change.getToShowTimeId(), 1,
                change.getOrderNumber(), "CHDR-" + change.getChangeNo(), seatList(change.getToSeatNo()))));
        if (!release.succeeded()) {
            scheduleRetry(change, "改签失败且退回目标场次库存失败：" + release.errorMessage(), now);
            return;
        }
        try {
            failChange(change, reason, now);
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签失败且退回目标场次库存失败：" + e.getMessage(), now);
        }
    }

    private void scheduleRetry(TicketChange change, String reason, LocalDateTime now) {
        int retries = nextRetryCount(change);
        long delaySeconds = backoffSeconds(retries);
        ticketChangeRepository.markRetry(change.getId(), retries, now.plusSeconds(delaySeconds), reason);
        log.warn("改签待重试 changeNo={} retry={} delay={}s reason={}", change.getChangeNo(), retries,
                delaySeconds, reason);
    }

    private void schedulePendingRetry(TicketChange change, int retries, LocalDateTime nextAttemptAt,
                                      String reason) {
        ticketChangeRepository.markPendingRetry(change.getId(), retries, nextAttemptAt, reason);
    }

    private void scheduleNextPendingRetry(TicketChange change, String reason, LocalDateTime now) {
        int nextRetries = nextRetryCount(change);
        schedulePendingRetry(change, nextRetries, now.plusSeconds(backoffSeconds(nextRetries)), reason);
    }

    private void markRefundRetry(TicketChange change, String reason, LocalDateTime now) {
        int retries = nextRetryCount(change);
        ticketChangeRepository.markRefundRetry(change.getId(), retries, now.plusSeconds(backoffSeconds(retries)), reason);
    }

    private int retryCount(TicketChange change) {
        return change.getRetryCount() == null ? 0 : change.getRetryCount();
    }

    private int nextRetryCount(TicketChange change) {
        return retryCount(change) + 1;
    }

    private TicketChange reload(TicketChange change) {
        return ticketChangeRepository.findByChangeNo(change.getChangeNo()).orElse(change);
    }

    private boolean hasSupplement(TicketChange change) {
        return change.getPriceDiff() != null && change.getPriceDiff().signum() > 0;
    }

    private record RemoteCall<T>(T value, RuntimeException error) {

        boolean succeeded() {
            return error == null;
        }

        boolean businessRejected() {
            return error instanceof BusinessException;
        }

        String errorMessage() {
            return error == null ? null : error.getMessage();
        }
    }

    private <T> RemoteCall<T> remote(Supplier<Result<T>> call) {
        try {
            return new RemoteCall<>(RemoteResults.requireSuccess(call.get()), null);
        } catch (RuntimeException e) {
            return new RemoteCall<>(null, e);
        }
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
                filter(category -> Objects.equals(category.name(), ticket.getCategoryName())).
                filter(category -> category.price() != null && ticket.getPrice() != null
                        && category.price().compareTo(ticket.getPrice()) == 0).
                findFirst().
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                        "目标场次没有可改签的同价票档，请选择目标票档"));
    }

    private void rejectChange(String reason) {
        throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, reason);
    }

    private BigDecimal requireTicketPrice(Ticket ticket) {
        if (ticket.getPrice() == null || ticket.getPrice().signum() < 0) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "电子票缺少有效票价，无法改签");
        }
        return ticket.getPrice();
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

    /** 改签沿用原票标识与审计字段，替换目标场次、座位和价格。 */
    private Ticket buildChangedTicket(Ticket ticket, TicketChange change) {
        int changeCount = ticket.getChangeCount() == null ? 0 : ticket.getChangeCount();
        Ticket changed = ticket.toBuilder().
                showTimeId(change.getToShowTimeId()).
                showTime(change.getToShowTime()).
                categoryId(change.getToCategoryId()).
                categoryName(change.getToCategoryName()).
                seatNo(change.getToSeatNo()).
                seatInfo(change.getToSeatInfo()).
                price(change.getToPrice() == null ? ticket.getPrice() : change.getToPrice()).
                status(Ticket.STATUS_VALID).
                changeCount(changeCount + 1).
                build();
        changed.setId(ticket.getId());
        changed.setCreateTime(ticket.getCreateTime());
        changed.setUpdateTime(ticket.getUpdateTime());
        changed.setDeleted(ticket.getDeleted());
        return changed;
    }

    private String nextChangeNo(Ticket ticket) {
        String random = UUID.randomUUID().toString().replace("-", "").
                substring(0, 6).toUpperCase(Locale.ROOT);
        return "CHG" + ticket.getTicketCode() + "-" + random;
    }

    private String nextChangeRefundNo(TicketChange change) {
        String orderNumber = change.getOrderNumber();
        String gene = orderNumber.length() <= 4 ? orderNumber
                : orderNumber.substring(orderNumber.length() - 4);
        return "CHR" + change.getChangeNo() + "-" + gene;
    }
}
