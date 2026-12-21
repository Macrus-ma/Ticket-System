package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.ticket.TicketChange;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface TicketChangeRepository extends IService<TicketChange> {

    Optional<TicketChange> findByChangeNo(String changeNo);

    default TicketChange reload(TicketChange change) {
        return findByChangeNo(change.getChangeNo()).orElse(change);
    }

    Optional<TicketChange> findLatestByTicketId(Long ticketId);

    List<TicketChange> findDue(LocalDateTime now, int limit);

    /** 待补款且到达轮询时间的改签申请 */
    List<TicketChange> findPendingPay(LocalDateTime now, int limit);

    /** 到期需要推进退差退款子流程或检查迟到支付的改签申请 */
    List<TicketChange> findRefundDue(LocalDateTime now, int limit);

    int markSuccess(Long id, LocalDateTime completedAt);

    int markFailed(Long id, String failReason, LocalDateTime completedAt);

    int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason);

    int updateToSeatInfo(Long id, String toSeatInfo);

    int markPendingPay(Long id, String payChannel, String payBillNo, LocalDateTime payExpireAt,
                       LocalDateTime nextAttemptAt);

    int markPaid(Long id, LocalDateTime paidTime, LocalDateTime nextAttemptAt);

    int markPendingRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason);

    int markFailedFromPending(Long id, String failReason, LocalDateTime completedAt);

    int markRefundInitiated(Long id, String refundRequestNo, String refundPurpose, LocalDateTime nextAttemptAt);

    int markRefundSuccess(Long id);

    int markRefundFailed(Long id, String failReason);

    int markRefundRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason);

    int scheduleLateCheck(Long id, int retryCount, LocalDateTime nextAttemptAt);
}
