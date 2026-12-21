package com.ticket.admin.entity.ratelimit;

import java.util.List;
import java.util.Set;

/**
 * 网关限流规则领域模型。
 * <p>
 * dimension 用字符串而不是网关的 RateLimitDimension 枚举：本服务与网关是独立模块，
 * 为了一个枚举把网关实现引入定制化服务会形成反向依赖；合法性由应用层按 {@link #SUPPORTED_DIMENSIONS} 统一校验。
 * paths 在库里是分隔符拼接的字符串，拆分成列表的动作放在仓储实现里，业务层只看到「规则由哪些 Ant 路径组成」。
 * </p>
 *
 * @param id            雪花 ID
 * @param name          规则名，写入 Redis Hash 的 field，必须唯一
 * @param paths         Ant 路径列表（网关按第一条命中的规则生效）
 * @param dimension     限流维度：USER / IP / AUTO
 * @param limit         窗口内允许的请求数
 * @param windowSeconds 窗口长度（秒）
 * @param priority      匹配优先级，数字越小越先匹配（网关按 priority 升序重排）
 * @param enabled       是否启用；只有启用的规则才会写入 Redis 供网关加载
 */
public record RateLimitRule(
        Long id,
        String name,
        List<String> paths,
        String dimension,
        int limit,
        long windowSeconds,
        int priority,
        boolean enabled
) {

    /** 合法限流维度，取值与网关 RateLimitDimension 枚举保持一致 */
    public static final Set<String> SUPPORTED_DIMENSIONS = Set.of("USER", "IP", "AUTO");
}
