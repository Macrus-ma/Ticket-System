package com.ticket.agent.interfaces.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 结构化意图识别请求。
 */
public record IntentRequest(
        @NotBlank(message = "text 不能为空") String text
) {
}
