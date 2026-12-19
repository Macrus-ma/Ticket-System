package com.ticket.customize.interfaces.dto;

import java.util.List;

/**
 * 管理端限流规则列表项。enabled 用 0/1 与数据库 TINYINT 保持一致，前端直接按开关渲染。
 */
public record RateLimitRuleResponse(
        Long id,
        String name,
        List<String> paths,
        String dimension,
        Integer limit,
        Long windowSeconds,
        Integer priority,
        Integer enabled
) {
}
