package com.ticket.trade.service.impl.ticket;

import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import com.ticket.trade.service.ticket.TicketChangePaymentService;
import com.ticket.trade.service.ticket.TicketChangeService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class TicketChangePaymentServiceImpl implements TicketChangePaymentService {

    private static final Logger log = LoggerFactory.getLogger(TicketChangePaymentServiceImpl.class);

    private final TicketChangeRepository ticketChangeRepository;
    private final TicketChangePersistenceService ticketChangePersistenceService;
    private final ProgramClient programClient;
    private final PayClient payClient;
    private final TicketChangeService ticketChangeService;

    /** 查询改签补款支付单（含渠道收银台地址），失败时降级为空，不影响改签详情读取 */
    @Override
    public PayBillDTO queryPayBill(TicketChange change) {
        if (change == null || !StringUtils.hasText(change.getPayBillNo())) {
            return null;
        }
        var call = TicketChangeRemoteCall.invoke(() -> payClient.getByOutOrderNo(change.getPayBillNo()));
        if (!call.succeeded()) {
            log.warn("查询改签补款支付单失败 changeNo={} payBillNo={}", change.getChangeNo(), change.getPayBillNo(),
                    call.error());
            return null;
        }
        return call.value();
    }

    /** 轮询待补款改签：支付成功进入换票，超时释放目标库存并撤销；查询异常不误取消 */
    @Override
    public void pollPendingPay(TicketChange change) {
        if (change == null || change.getStatus() != TicketChange.STATUS_PENDING_PAY) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        var query = TicketChangeRemoteCall.invoke(() -> payClient.getByOutOrderNo(change.getPayBillNo()));
        // 查询异常时不能仅凭本地截止时间取消已付款的改签申请。
        if (!query.succeeded()) {
            scheduleNextPendingRetry(change, "查询改签补款状态失败：" + query.error().getMessage(), now);
            log.warn("查询改签补款支付单失败，稍后重试 changeNo={} payBillNo={}",
                    change.getChangeNo(), change.getPayBillNo(), query.error());
            return;
        }

        PayBillDTO bill = query.value();
        if (bill != null && Integer.valueOf(PayStatus.PAID.getCode()).equals(bill.status())) {
            resumePaidChange(change, now);
            return;
        }
        if (change.getPayExpireAt() != null && !now.isBefore(change.getPayExpireAt())) {
            cancelPendingChange(change, "改签补款超时，改签已取消", now);
            return;
        }
        ticketChangeRepository.markPendingRetry(change.getId(), TicketChangeRetryPolicy.current(change),
                now.plusSeconds(5), "");
    }

    private void resumePaidChange(TicketChange change, LocalDateTime now) {
        int updated = ticketChangeRepository.markPaid(change.getId(), now, now);
        TicketChange latest = ticketChangeRepository.reload(change);
        // 其他任务抢先推进时，只恢复已支付且仍在换票中的任务。
        if (updated == 0 && (latest.getStatus() != TicketChange.STATUS_PROCESSING || latest.getPaidTime() == null)) {
            return;
        }
        ticketChangeService.process(latest);
    }

    private void cancelPendingChange(TicketChange change, String reason, LocalDateTime now) {
        var release = TicketChangeRemoteCall.invoke(() ->
                programClient.releaseTicketStock(TicketChangeStockRequests.releaseTarget(change)));
        if (!release.succeeded()) {
            scheduleNextPendingRetry(change, "补款超时撤销待释放目标库存：" + release.error().getMessage(), now);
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

    private void scheduleNextPendingRetry(TicketChange change, String reason, LocalDateTime now) {
        int retries = TicketChangeRetryPolicy.next(change);
        ticketChangeRepository.markPendingRetry(change.getId(), retries,
                now.plusSeconds(TicketChangeRetryPolicy.backoffSeconds(retries)), reason);
    }
}
