package com.ticket.notification.service;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.NotificationDelivery;

public interface NotificationDeliveryAdminService {

    PageResult<NotificationDelivery> pageFailed(int page, int size);

    void retry(Long id, Long operatorId);
}
