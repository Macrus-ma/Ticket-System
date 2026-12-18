package com.ticket.ticket.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.ticket.application.TicketOrderReconcileService;
import com.ticket.ticket.application.TicketReconcileResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 票务服务管理端运维接口，仅 ADMIN 可调用。
 */
@Tag(name = "票务服务-管理端-运维", description = "历史已支付订单补票")
@RestController
@RequestMapping("/ticket/admin")
public class TicketAdminController {

    private final TicketOrderReconcileService reconcileService;

    public TicketAdminController(TicketOrderReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @Operation(summary = "手动补票", description = "按支付时间范围为缺票的已支付订单补票；不传开始时间默认回看配置的小时数")
    @PostMapping("/backfill")
    public Result<TicketReconcileResult> backfill(@RequestBody(required = false) BackfillRequest request) {
        UserContext.requireAdmin();
        return Result.ok(reconcileService.backfill(request == null ? null : request.fromPayTime()));
    }

    public record BackfillRequest(LocalDateTime fromPayTime) {
    }
}
