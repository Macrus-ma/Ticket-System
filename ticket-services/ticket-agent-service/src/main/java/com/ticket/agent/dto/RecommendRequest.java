package com.ticket.agent.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 节目推荐解析请求。
 */
public record RecommendRequest(
        @NotBlank(message = "text 不能为空") String text
) {
}
