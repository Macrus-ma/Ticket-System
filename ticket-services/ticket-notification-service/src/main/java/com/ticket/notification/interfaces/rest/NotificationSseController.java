package com.ticket.notification.interfaces.rest;

import com.ticket.common.core.context.UserContext;
import com.ticket.notification.application.NotificationInboxService;
import com.ticket.notification.application.NotificationSseRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 未读数实时推送接口。首帧立即返回当前未读数，后续由未读数变化事件触发更新；
 * 客户端断线重连时会再次收到首帧，EventSource 会自动处理重连。
 */
@Tag(name = "通知服务", description = "站内信、未读数与已读操作")
@RestController
@RequestMapping("/notification/notifications")
public class NotificationSseController {

    private final NotificationInboxService inboxService;
    private final NotificationSseRegistry sseRegistry;
    private final long timeoutMs;

    public NotificationSseController(NotificationInboxService inboxService,
                                     NotificationSseRegistry sseRegistry,
                                     @Value("${ticket.notification.sse.timeout-ms:1800000}") long timeoutMs) {
        this.inboxService = inboxService;
        this.sseRegistry = sseRegistry;
        this.timeoutMs = Math.max(0L, timeoutMs);
    }

    @Operation(summary = "未读数 SSE 流", description = "事件名 unread，data 为当前未读数；与站内信读写保持最终一致")
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletResponse response) {
        Long userId = UserContext.requireUserId();
        long unreadCount = inboxService.unreadCount(userId);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        SseEmitter emitter = new SseEmitter(timeoutMs);
        sseRegistry.register(userId, emitter);
        sseRegistry.sendToEmitter(userId, emitter, unreadCount);
        return emitter;
    }
}
