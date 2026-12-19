package com.ticket.customize.infrastructure.cache;

import java.util.List;

/**
 * 写入 Redis 的限流规则 JSON 结构。
 * <p>
 * 这是定制化服务与网关之间唯一的共享契约（网关的 DynamicRateLimitRuleSource 按同名字段反序列化），
 * 所以单独定义在这里并保持字段名稳定，不要直接序列化领域模型或 PO，避免内部字段变动破坏契约。
 * </p>
 * <p>
 * 对应 JSON：{@code {"name":"auth","paths":["/api/..."],"dimension":"IP","limit":10,"windowSeconds":60,"priority":10}}
 * 注意字段名是 limit（不是数据库列 limit_count），网关按此名字读取。
 * </p>
 */
public record RateLimitRuleCacheEntry(
        String name,
        List<String> paths,
        String dimension,
        int limit,
        long windowSeconds,
        int priority
) {
}
