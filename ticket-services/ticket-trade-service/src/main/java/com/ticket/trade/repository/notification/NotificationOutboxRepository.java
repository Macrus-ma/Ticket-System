package com.ticket.trade.repository.notification;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.notification.NotificationOutboxEvent;

import java.time.LocalDateTime;
import java.util.List;

public interface NotificationOutboxRepository extends IService<NotificationOutboxEvent> {

    boolean existsByEventId(String eventId);

    List<NotificationOutboxEvent> findDue(LocalDateTime now, int limit);

    boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil);

    boolean markSent(Long id, String token, LocalDateTime sentAt);

    boolean markRetry(Long id, String token, LocalDateTime nextRetryAt, String lastError);

    long countPending();

    LocalDateTime findOldestPendingCreateTime();

    long countSentBefore(LocalDateTime cutoff);

    long deleteSentBefore(LocalDateTime cutoff);
}
