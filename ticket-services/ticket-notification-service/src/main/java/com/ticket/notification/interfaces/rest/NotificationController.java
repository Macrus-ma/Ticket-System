package com.ticket.notification.interfaces.rest;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.notification.application.NotificationInboxService;
import com.ticket.notification.domain.model.Notification;
import com.ticket.notification.interfaces.assembler.NotificationAssembler;
import com.ticket.notification.interfaces.dto.NotificationResponse;
import com.ticket.notification.interfaces.dto.UnreadCountResponse;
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
 * 用户站内信接口。只做参数接收、调用应用服务、组装响应；业务规则在应用层。
 */
@Tag(name = "通知服务", description = "站内信、未读数与已读操作")
@RestController
@RequestMapping("/notification/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationInboxService inboxService;

    @Operation(summary = "我的通知分页", description = "按时间倒序，size 最大 100")
    @GetMapping
    public Result<PageResult<NotificationResponse>> list(@RequestParam(value = "page", defaultValue = "1") int page,
                                                         @RequestParam(value = "size", defaultValue = "10") int size) {
        Long userId = UserContext.requireUserId();
        PageResult<Notification> result = inboxService.pageMine(userId, page, size);
        return Result.ok(PageResult.of(result.records().stream().map(NotificationAssembler::toResponse).toList(),
                result.total(), result.page(), result.size()));
    }

    @Operation(summary = "未读数", description = "铃铛角标使用")
    @GetMapping("/unread-count")
    public Result<UnreadCountResponse> unreadCount() {
        return Result.ok(new UnreadCountResponse(inboxService.unreadCount(UserContext.requireUserId())));
    }

    @Operation(summary = "标记单条已读", description = "只能操作自己的通知，重复标记幂等")
    @PostMapping("/{id}/read")
    public Result<Void> markRead(@PathVariable("id") Long id) {
        inboxService.markRead(id, UserContext.requireUserId());
        return Result.ok();
    }

    @Operation(summary = "全部标记已读", description = "返回本次实际标记的数量")
    @PostMapping("/read-all")
    public Result<Integer> markAllRead() {
        return Result.ok(inboxService.markAllRead(UserContext.requireUserId()));
    }
}
