package com.ticket.agent.interfaces.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 新增用户显式偏好请求。长度与数量上限由服务按配置校验，避免把可配置阈值写死在注解里。
 */
public record PreferenceRequest(
        @NotBlank(message = "偏好内容不能为空")
        String content
) {
}
