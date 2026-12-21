package com.ticket.notification.controller;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.notification.converter.NotificationPreferenceAssembler;
import com.ticket.notification.dto.NotificationPreferenceRequest;
import com.ticket.notification.entity.NotificationPreference;
import com.ticket.notification.service.NotificationPreferenceService;
import com.ticket.notification.vo.NotificationPreferenceResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 当前用户的邮件/短信通知偏好。站内信始终发送，不受这里的开关影响。
 */
@Tag(name = "通知服务", description = "站内信、未读数、已读操作与站外通知偏好")
@RestController
@RequestMapping("/notification/preferences")
@RequiredArgsConstructor
public class NotificationPreferenceController {

    private final NotificationPreferenceService preferenceService;

    @Operation(summary = "查询我的通知偏好", description = "未保存过时默认邮件和短信都开启")
    @GetMapping
    public Result<NotificationPreferenceResponse> get() {
        NotificationPreference preference = preferenceService.get(UserContext.requireUserId());
        return Result.ok(NotificationPreferenceAssembler.toResponse(preference));
    }

    @Operation(summary = "保存我的通知偏好", description = "只影响之后消费的通知；站内信始终接收")
    @PutMapping
    public Result<NotificationPreferenceResponse> update(@Valid
                                                         @RequestBody NotificationPreferenceRequest request) {
        NotificationPreference preference = preferenceService.update(
                UserContext.requireUserId(), request.emailEnabled(), request.smsEnabled());
        return Result.ok(NotificationPreferenceAssembler.toResponse(preference));
    }
}
