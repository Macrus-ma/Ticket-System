package com.ticket.notification.interfaces.rest;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.notification.application.NotificationDeadLetterService;
import com.ticket.notification.domain.model.NotificationDeadLetter;
import com.ticket.notification.interfaces.assembler.NotificationDeadLetterAssembler;
import com.ticket.notification.interfaces.dto.NotificationDeadLetterResponse;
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
 * 通知死信管理接口。只允许管理员查看和重放，重放会重新发布到主队列由消费者异步处理。
 */
@Tag(name = "通知管理", description = "通知死信查询与重放")
@RestController
@RequestMapping("/notification/admin/dead-letters")
@RequiredArgsConstructor
public class NotificationAdminController {

    private final NotificationDeadLetterService deadLetterService;

    @Operation(summary = "死信分页", description = "待处理在前，按创建时间倒序，size 最大 100")
    @GetMapping
    public Result<PageResult<NotificationDeadLetterResponse>> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        UserContext.requireAdmin();
        PageResult<NotificationDeadLetter> result = deadLetterService.page(page, size);
        return Result.ok(PageResult.of(result.records().stream()
                        .map(NotificationDeadLetterAssembler::toResponse).toList(),
                result.total(), result.page(), result.size()));
    }

    @Operation(summary = "重放死信", description = "原始消息重新发布到主队列，幂等由消费端保证")
    @PostMapping("/{id}/replay")
    public Result<Void> replay(@PathVariable("id") Long id) {
        UserContext.requireAdmin();
        deadLetterService.replay(id, UserContext.requireUserId());
        return Result.ok();
    }
}
