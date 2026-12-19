package com.ticket.notification.interfaces.rest;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.notification.application.NotificationDeliveryAdminService;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.interfaces.assembler.NotificationDeliveryAssembler;
import com.ticket.notification.interfaces.dto.NotificationDeliveryResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 失败站外投递的管理接口。只有管理员可查看和重试，重试会回到 dispatcher 的异步重试流程。
 */
@Tag(name = "通知管理", description = "失败站外投递查询与重试")
@RestController
@RequestMapping("/notification/admin/deliveries")
@RequiredArgsConstructor
public class NotificationAdminDeliveryController {

    private final NotificationDeliveryAdminService deliveryService;

    @Operation(summary = "失败投递分页", description = "仅返回最终失败的投递，按创建时间倒序，size 最大 100")
    @GetMapping
    public Result<PageResult<NotificationDeliveryResponse>> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        UserContext.requireAdmin();
        PageResult<NotificationDelivery> result = deliveryService.pageFailed(page, size);
        return Result.ok(PageResult.of(result.records().stream()
                        .map(NotificationDeliveryAssembler::toResponse).toList(),
                result.total(), result.page(), result.size()));
    }

    @Operation(summary = "重试失败投递", description = "把最终失败记录重置为待投递，由后台异步重试，幂等由条件更新保证")
    @PostMapping("/{id}/retry")
    public Result<Void> retry(@PathVariable("id") Long id) {
        UserContext.requireAdmin();
        deliveryService.retry(id, UserContext.requireUserId());
        return Result.ok();
    }
}
