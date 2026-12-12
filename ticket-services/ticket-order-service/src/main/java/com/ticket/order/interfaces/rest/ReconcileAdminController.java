package com.ticket.order.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.exception.ForbiddenException;
import com.ticket.order.application.reconcile.ReconcileApplicationService;
import com.ticket.order.application.reconcile.ReconcileCommand;
import com.ticket.order.application.reconcile.ReconcileReport;
import com.ticket.order.domain.model.ReconcileRecord;
import com.ticket.order.interfaces.dto.ReconcileRecordDTO;
import com.ticket.order.interfaces.dto.ReconcileRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;

/**
 * 对账管理端接口（ADMIN）。
 * <p>
 * POST /order/admin/reconcile 手动触发一次对账；GET /order/admin/reconcile/records 查看最近落库结果。
 * 仅做参数接收、管理员校验与响应组装，判定逻辑在应用层 + 纯逻辑分类器。
 * 网关已做 JWT + 角色注入，这里再校验一次，防止绕过网关直连服务管理接口裸奔。
 * </p>
 */
@Tag(name = "订单服务-对账", description = "库存/订单/支付三方对账，管理端接口（需要 ADMIN 角色）")
@RestController
@RequestMapping("/order/admin")
public class ReconcileAdminController {

    /** 手动扫描默认回看最近 1 小时，与定时任务窗口保持一致 */
    private static final long DEFAULT_WINDOW_HOURS = 1L;

    /** 请求体缺省时的兜底请求，避免 reconcile 里四处判空 request */
    private static final ReconcileRequest EMPTY_REQUEST = new ReconcileRequest(null, null, null, null, null);

    private final ReconcileApplicationService reconcileApplicationService;

    public ReconcileAdminController(ReconcileApplicationService reconcileApplicationService) {
        this.reconcileApplicationService = reconcileApplicationService;
    }

    @Operation(summary = "[管理端] 手动触发三方对账",
            description = "默认回看最近 1 小时；6 类 finding（缺扣减/缺释放/缺支付单/状态不一致/金额不一致/UNKNOWN）分级返回")
    @PostMapping("/reconcile")
    public Result<ReconcileReport> reconcile(@RequestBody(required = false) ReconcileRequest request) {
        requireAdmin();
        ReconcileRequest effective = request == null ? EMPTY_REQUEST : request;
        LocalDateTime to = parseTime(effective.to(), "to").orElse(LocalDateTime.now());
        LocalDateTime from = parseTime(effective.from(), "from").orElse(to.minusHours(DEFAULT_WINDOW_HOURS));
        ReconcileCommand command = new ReconcileCommand(
                from,
                to,
                effective.limit(),
                effective.pageSize(),
                Boolean.TRUE.equals(effective.persist()));
        return Result.ok(reconcileApplicationService.reconcile(command));
    }

    @Operation(summary = "[管理端] 查看最近的对账结果", description = "按时间倒序返回落库的 d_reconcile_record，limit 默认 100")
    @GetMapping("/reconcile/records")
    public Result<List<ReconcileRecordDTO>> records(@RequestParam(value = "limit", defaultValue = "100") int limit) {
        requireAdmin();
        List<ReconcileRecordDTO> records = reconcileApplicationService.listRecentRecords(limit).stream()
                .map(ReconcileRecordDTO::from)
                .toList();
        return Result.ok(records);
    }

    /**
     * 支持带时区和不带时区两种 ISO 写法；解析失败给出明确示例，避免前端反复试错。
     * 返回空表示该字段未提供，由调用方按“回看最近 1 小时”补默认值。
     */
    private Optional<LocalDateTime> parseTime(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String text = value.trim();
        try {
            return Optional.of(OffsetDateTime.parse(text).toLocalDateTime());
        } catch (DateTimeParseException ignored) {
            // 继续尝试不带时区的 LocalDateTime
        }
        try {
            return Optional.of(LocalDateTime.parse(text));
        } catch (DateTimeParseException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    fieldName + " 必须是 ISO 时间，例如 2026-12-09T10:00:00 或 2026-12-09T10:00:00+08:00");
        }
    }

    private void requireAdmin() {
        if (!UserContext.isAdmin()) {
            throw new ForbiddenException("管理端接口需要 ADMIN 角色");
        }
    }
}
