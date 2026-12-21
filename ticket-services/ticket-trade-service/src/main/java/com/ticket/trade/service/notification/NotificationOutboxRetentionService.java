package com.ticket.trade.service.notification;

import com.ticket.trade.dto.notification.NotificationOutboxRetentionCleanupResult;
import com.ticket.trade.dto.notification.NotificationOutboxRetentionPreview;

public interface NotificationOutboxRetentionService {

    NotificationOutboxRetentionPreview preview();

    NotificationOutboxRetentionCleanupResult cleanup();
}
