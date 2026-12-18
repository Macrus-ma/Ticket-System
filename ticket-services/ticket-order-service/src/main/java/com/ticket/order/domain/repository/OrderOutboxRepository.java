package com.ticket.order.domain.repository;

import com.ticket.order.domain.model.OrderOutboxEvent;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 下单事件发件箱仓储（领域端口）。
 * <p>
 * 状态更新全部是带「起始状态」条件的 CAS，重复投递、死信补偿、消费确认并发时不会互相覆盖。
 * </p>
 */
public interface OrderOutboxRepository {

    /** 写入待投递事件；同订单号重复写入视为幂等成功 */
    void save(OrderOutboxEvent event);

    Optional<OrderOutboxEvent> findByOrderNumber(String orderNumber);

    boolean claim(String orderNumber, String token, LocalDateTime now, LocalDateTime until);

    /** PENDING/SENT → SENT，并重置下一次巡检时间 */
    boolean markSent(String orderNumber, String token, LocalDateTime nextRetryTime);

    /** 投递失败：失败次数 +1，按退避时间安排下一次重试 */
    boolean markRetry(String orderNumber, String token, LocalDateTime nextRetryTime, String error);

    /** PENDING/SENT/LOCAL_PENDING → CONSUMED（消费成功、已落库或本地落单事件已投递） */
    boolean markConsumed(String orderNumber);

    /** 批量确认已投递的本地落单事件；空集合直接忽略，减少巡检并发时的逐条更新。 */
    void markConsumedBatch(List<String> orderNumbers);

    /** PENDING/SENT → DEAD（重试耗尽/超时），调用方负责库存补偿 */
    boolean markDead(String orderNumber, String token, String error);

    /** 到期待处理事件：状态 PENDING/SENT/LOCAL_PENDING 且 next_retry_time 已到，按到期时间升序 */
    List<OrderOutboxEvent> findDue(LocalDateTime now, int limit);
}
