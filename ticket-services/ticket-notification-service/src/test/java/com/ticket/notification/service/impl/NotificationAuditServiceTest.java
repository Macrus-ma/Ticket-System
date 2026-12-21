package com.ticket.notification.service.impl;

import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditResult;
import com.ticket.notification.enums.NotificationAuditTargetType;
import com.ticket.notification.service.NotificationAuditService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationAuditServiceTest {

    private final InMemoryNotificationAuditRepository repository = new InMemoryNotificationAuditRepository();
    private final NotificationAuditService service = new NotificationAuditServiceImpl(repository);

    @Test
    @DisplayName("审计分页参数越界时收敛到合法范围")
    void clampsPage() {
        service.page(0, 1000, null, null, null);

        assertThat(repository.page).isEqualTo(1);
        assertThat(repository.size).isEqualTo(100);
    }

    @Test
    @DisplayName("审计说明超长时截断，避免撑破数据库列")
    void truncatesDetail() {
        service.recordFailure(NotificationAuditAction.FAILED_DELIVERY_RETRY, NotificationAuditTargetType.DELIVERY,
                "10", 99L, "FAILED", "FAILED", NotificationAuditResult.REJECTED, "原因".repeat(300));

        assertThat(repository.audits.getFirst().getDetail()).hasSize(500);
        assertThat(repository.audits.getFirst().getResult()).isEqualTo(NotificationAuditResult.REJECTED);
    }
}
