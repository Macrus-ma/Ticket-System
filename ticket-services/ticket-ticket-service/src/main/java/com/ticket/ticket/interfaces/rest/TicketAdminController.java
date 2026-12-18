package com.ticket.ticket.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.ticket.application.TicketOrderReconcileService;
import com.ticket.ticket.application.TicketReconcileResult;
import com.ticket.ticket.application.TicketVerifierAssignmentService;
import com.ticket.ticket.domain.model.TicketVerifierAssignment;
import com.ticket.ticket.interfaces.dto.GrantVerifierRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 票务服务管理端运维接口，仅 ADMIN 可调用。
 */
@Tag(name = "票务服务-管理端-运维", description = "历史已支付订单补票")
@RestController
@RequestMapping("/ticket/admin")
public class TicketAdminController {

    private final TicketOrderReconcileService reconcileService;
    private final TicketVerifierAssignmentService assignmentService;

    public TicketAdminController(TicketOrderReconcileService reconcileService,
                                 TicketVerifierAssignmentService assignmentService) {
        this.reconcileService = reconcileService;
        this.assignmentService = assignmentService;
    }

    @Operation(summary = "手动补票", description = "按支付时间范围为缺票的已支付订单补票；不传开始时间默认回看配置的小时数")
    @PostMapping("/backfill")
    public Result<TicketReconcileResult> backfill(@RequestBody(required = false) BackfillRequest request) {
        UserContext.requireAdmin();
        return Result.ok(reconcileService.backfill(request == null ? null : request.fromPayTime()));
    }

    @Operation(summary = "核销员授权列表", description = "可按用户筛选；programId/showTimeId 为 0 表示不限定")
    @GetMapping("/verifiers")
    public Result<List<AssignmentView>> listVerifiers(
            @RequestParam(value = "userId", required = false) Long userId) {
        UserContext.requireAdmin();
        return Result.ok(assignmentService.list(userId).stream().map(this::toView).toList());
    }

    @Operation(summary = "授予核销员权限", description = "只允许给 CHECKER/ADMIN 角色授权；可按节目或场次限定，0 表示不限定")
    @PostMapping("/verifiers")
    public Result<AssignmentView> grantVerifier(@Valid @RequestBody GrantVerifierRequest request) {
        return Result.ok(toView(assignmentService.grant(request.userId(), request.programId(),
                request.showTimeId())));
    }

    @Operation(summary = "停用核销员授权", description = "停用后不再允许该核销员核销对应范围，历史记录保留")
    @DeleteMapping("/verifiers/{id}")
    public Result<AssignmentView> disableVerifier(@PathVariable("id") Long id) {
        return Result.ok(toView(assignmentService.disable(id)));
    }

    private AssignmentView toView(TicketVerifierAssignment assignment) {
        return new AssignmentView(assignment.id(), assignment.userId(), assignment.programId(),
                assignment.showTimeId(), assignment.enabled(), assignment.createdBy(), assignment.createTime());
    }

    public record BackfillRequest(LocalDateTime fromPayTime) {
    }

    public record AssignmentView(Long id, Long userId, Long programId, Long showTimeId, Integer enabled,
                                 Long createdBy, LocalDateTime createTime) {
    }
}
