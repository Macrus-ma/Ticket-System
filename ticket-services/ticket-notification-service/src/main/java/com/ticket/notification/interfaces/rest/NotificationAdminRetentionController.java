package com.ticket.notification.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.notification.application.NotificationRetentionCleanupResult;
import com.ticket.notification.application.NotificationRetentionPreview;
import com.ticket.notification.application.NotificationRetentionService;
import com.ticket.notification.interfaces.assembler.NotificationRetentionAssembler;
import com.ticket.notification.interfaces.dto.NotificationRetentionCleanupResponse;
import com.ticket.notification.interfaces.dto.NotificationRetentionPreviewResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知数据保留清理管理接口：只清理已读、已结束或已重放的数据，待处理数据不受影响。
 */
@Tag(name = "通知管理", description = "通知数据保留清理预览与手动执行")
@RestController
@RequestMapping("/notification/admin/retention")
@RequiredArgsConstructor
public class NotificationAdminRetentionController {

    private final NotificationRetentionService retentionService;

    @Operation(summary = "清理预览", description = "按当前保留期统计待清理数量，不修改数据")
    @GetMapping("/preview")
    public Result<NotificationRetentionPreviewResponse> preview() {
        UserContext.requireAdmin();
        NotificationRetentionPreview preview = retentionService.preview();
        return Result.ok(NotificationRetentionAssembler.toPreviewResponse(preview));
    }

    @Operation(summary = "手动执行清理", description = "删除当前已到期数据，由定时任务或管理员手动触发")
    @PostMapping("/cleanup")
    public Result<NotificationRetentionCleanupResponse> cleanup() {
        UserContext.requireAdmin();
        NotificationRetentionCleanupResult result = retentionService.cleanup();
        return Result.ok(NotificationRetentionAssembler.toCleanupResponse(result));
    }
}
