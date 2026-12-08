package com.ticket.agent.interfaces.dto;

/**
 * 从自然语言中解析出的推荐条件，供前端直接拼节目列表查询参数。
 */
public record RecommendResponse(String keyword, String city, String category) {
}
