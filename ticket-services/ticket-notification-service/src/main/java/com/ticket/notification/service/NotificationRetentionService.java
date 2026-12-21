package com.ticket.notification.service;

import com.ticket.notification.dto.NotificationRetentionCleanupResult;
import com.ticket.notification.dto.NotificationRetentionPreview;

public interface NotificationRetentionService {

    NotificationRetentionPreview preview();

    NotificationRetentionCleanupResult cleanup();
}
