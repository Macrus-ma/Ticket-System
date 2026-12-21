package com.ticket.notification.service;

import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.NotificationDeadLetter;

public interface NotificationDeadLetterService {

    void record(NotificationEvent event, String messageJson, String errorMessage, int attempts);

    void recordUnparseable(String messageJson, String errorMessage, int attempts);

    PageResult<NotificationDeadLetter> page(int page, int size);

    void replay(Long id, Long operatorId);
}
