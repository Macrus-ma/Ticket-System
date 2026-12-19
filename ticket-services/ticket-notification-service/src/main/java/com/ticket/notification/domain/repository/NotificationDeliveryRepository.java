package com.ticket.notification.domain.repository;

import com.ticket.notification.domain.model.NotificationDelivery;

import java.time.LocalDateTime;
import java.util.List;

public interface NotificationDeliveryRepository {

    void insert(NotificationDelivery delivery);

    List<NotificationDelivery> findDue(LocalDateTime now, int limit);

    boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil);

    void markSent(Long id, String token, int attempts, LocalDateTime sentAt);

    void markRetry(Long id, String token, int attempts, LocalDateTime nextRetryAt, String lastError);

    void markFailed(Long id, String token, int attempts, String lastError);
}
