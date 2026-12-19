package com.ticket.trade.notification.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.trade.notification.application.NotificationOutboxRetentionCleanupResult;
import com.ticket.trade.notification.application.NotificationOutboxRetentionPreview;
import com.ticket.trade.notification.application.NotificationOutboxRetentionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知 Outbox 保留清理管理接口，只允许管理员预览和手动执行。
 */
@Tag(name = "票务服务-管理端-通知 Outbox", description = "通知 Outbox 保留清理")
@RestController
@RequestMapping("/ticket/admin/notification-outbox/retention")
@RequiredArgsConstructor
public class NotificationOutboxRetentionAdminController {

    private final NotificationOutboxRetentionService retentionService;

    @Operation(summary = "Outbox 清理预览", description = "统计超过保留期的已中继事件数，不修改数据")
    @GetMapping("/preview")
    public Result<NotificationOutboxRetentionPreview> preview() {
        UserContext.requireAdmin();
        return Result.ok(retentionService.preview());
    }

    @Operation(summary = "手动清理 Outbox", description = "删除超过保留期的已中继事件，待中继事件不受影响")
    @PostMapping("/cleanup")
    public Result<NotificationOutboxRetentionCleanupResult> cleanup() {
        UserContext.requireAdmin();
        return Result.ok(retentionService.cleanup());
    }
}
