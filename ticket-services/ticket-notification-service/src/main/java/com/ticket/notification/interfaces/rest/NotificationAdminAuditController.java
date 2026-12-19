package com.ticket.notification.interfaces.rest;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.notification.application.NotificationAuditService;
import com.ticket.notification.domain.model.NotificationAudit;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditResult;
import com.ticket.notification.interfaces.assembler.NotificationAuditAssembler;
import com.ticket.notification.interfaces.dto.NotificationAuditResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知管理操作审计查询。死信重放、失败投递重试和用户偏好变更都会产生审计记录。
 */
@Tag(name = "通知管理", description = "通知管理操作审计查询")
@RestController
@RequestMapping("/notification/admin/audits")
@RequiredArgsConstructor
public class NotificationAdminAuditController {

    private final NotificationAuditService auditService;

    @Operation(summary = "审计分页", description = "按创建时间倒序，支持按操作、结果和操作人筛选，size 最大 100")
    @GetMapping
    public Result<PageResult<NotificationAuditResponse>> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestParam(value = "action", required = false) NotificationAuditAction action,
            @RequestParam(value = "result", required = false) NotificationAuditResult result,
            @RequestParam(value = "operatorId", required = false) Long operatorId) {
        UserContext.requireAdmin();
        PageResult<NotificationAudit> audits = auditService.page(page, size, action, result, operatorId);
        return Result.ok(PageResult.of(audits.records().stream()
                        .map(NotificationAuditAssembler::toResponse).toList(),
                audits.total(), audits.page(), audits.size()));
    }
}
