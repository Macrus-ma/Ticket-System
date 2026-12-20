package com.ticket.agent.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 提交回答反馈请求。rating 只允许 1（有用）或 -1（没用），
 * traceId 缺省时由后端按 chatId + userId 解析最近一条调用链路。
 */
public record FeedbackRequest(
        @NotBlank(message = "会话标识不能为空")
        @Size(max = 64, message = "会话标识不能超过 64 字")
        String chatId,
        @Size(max = 64, message = "链路标识不能超过 64 字")
        String traceId,
        @NotNull(message = "请选择反馈评分")
        Integer rating,
        @Size(max = 500, message = "反馈备注不能超过 500 字")
        String comment
) {
}
