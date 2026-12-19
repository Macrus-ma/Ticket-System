package com.ticket.trade.notification.domain.repository;

import com.ticket.trade.notification.domain.model.NotificationOutboxEvent;

import java.time.LocalDateTime;
import java.util.List;

public interface NotificationOutboxRepository {

    void insert(NotificationOutboxEvent event);

    boolean existsByEventId(String eventId);

    List<NotificationOutboxEvent> findDue(LocalDateTime now, int limit);

    boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil);

    void markSent(Long id, String token, LocalDateTime sentAt);

    void markRetry(Long id, String token, LocalDateTime nextRetryAt, String lastError);

    long countPending();

    LocalDateTime findOldestPendingCreateTime();

    long countSentBefore(LocalDateTime cutoff);

    long deleteSentBefore(LocalDateTime cutoff);
}
