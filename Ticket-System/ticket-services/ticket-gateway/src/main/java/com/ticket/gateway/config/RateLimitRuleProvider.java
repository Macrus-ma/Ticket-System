package com.ticket.gateway.config;

import java.util.List;

/**
 * 动态限流规则来源（可选实现）。
 * <p>
 * 默认限流规则来自 application.yml；当定制化规则服务把规则写入 Redis 后，
 * 由 {@code DynamicRateLimitRuleSource} 实现本接口提供最新规则，网关优先使用动态规则。
 * 两个来源都不需要网关重启，规则变更只影响下一次请求。
 * </p>
 */
public interface RateLimitRuleProvider {

    /**
     * 当前生效的规则（按优先级/声明顺序匹配）。
     * 返回空列表表示没有动态规则，网关回退到 yml 静态规则。
     */
    List<RateLimitProperties.Rule> currentRules();
}
