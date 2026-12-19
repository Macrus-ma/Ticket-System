package com.ticket.pay.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.domain.reconcile.ChannelReconcileCommand;
import com.ticket.pay.domain.reconcile.ChannelReconcileReport;
import com.ticket.pay.domain.reconcile.ChannelReconcileService;
import com.ticket.pay.interfaces.assembler.ChannelReconcileAssembler;
import com.ticket.pay.interfaces.dto.ChannelReconcileBatchResponse;
import com.ticket.pay.interfaces.dto.ChannelReconcileReportResponse;
import com.ticket.pay.interfaces.dto.ChannelReconcileRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 渠道侧对账管理接口（仅 ADMIN）。主对账只报告差异，不提供自动修复入口。
 */
@Tag(name = "支付服务-渠道对账")
@RestController
@RequestMapping("/pay/admin/reconcile")
@RequiredArgsConstructor
public class ChannelReconcileAdminController {

    private final ChannelReconcileService reconcileService;

    @Operation(summary = "手动执行渠道对账", description = "from/to 为空时默认对前一自然日；主对账只报告差异")
    @PostMapping
    public Result<ChannelReconcileReportResponse> run(
            @RequestBody(required = false) ChannelReconcileRequest request) {
        UserContext.requireAdmin();
        ChannelReconcileRequest target = request == null ? new ChannelReconcileRequest(null, null, null) : request;
        ChannelReconcileReport report = reconcileService.reconcile(new ChannelReconcileCommand(
                target.channel(), target.from(), target.to(), "MANUAL", UserContext.requireUserId()));
        return Result.ok(ChannelReconcileAssembler.toResponse(report));
    }

    @Operation(summary = "最近对账批次")
    @GetMapping("/batches")
    public Result<List<ChannelReconcileBatchResponse>> recentBatches(
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        UserContext.requireAdmin();
        return Result.ok(ChannelReconcileAssembler.toBatchResponses(reconcileService.recentBatches(limit)));
    }

    @Operation(summary = "按批次查询对账报告与差异明细")
    @GetMapping("/batches/{batchNo}")
    public Result<ChannelReconcileReportResponse> report(@PathVariable("batchNo") String batchNo) {
        UserContext.requireAdmin();
        ChannelReconcileReport report = reconcileService.findReport(batchNo).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "对账批次不存在"));
        return Result.ok(ChannelReconcileAssembler.toResponse(report));
    }
}
