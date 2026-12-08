package com.ticket.gateway.config;

import org.springframework.util.AntPathMatcher;

/**
 * 限流规则解析器（纯函数，便于单测）。
 * <p>
 * 输入请求路径与登录状态，输出「用哪条规则、按什么维度、限多少、窗口多长」。
 * 规则按声明顺序匹配，第一条命中即返回；支持 Ant 风格路径。
 * </p>
 */
public final class RateLimitRuleResolver {

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private RateLimitRuleResolver() {
    }

    /**
     * @param properties    限流配置
     * @param path          请求路径
     * @param authenticated 网关是否已注入登录用户
     */
    public static Decision resolve(RateLimitProperties properties, String path, boolean authenticated) {
        for (RateLimitProperties.Rule rule : properties.getRules()) {
            if (matches(rule, path)) {
                return new Decision(rule.getName(), dimensionOf(rule, authenticated),
                        Math.max(1, rule.getLimit()), Math.max(1L, rule.getWindowSeconds()));
            }
        }
        return new Decision("default", authenticated ? RateLimitDimension.USER : RateLimitDimension.IP,
                Math.max(1, properties.getDefaultLimit()), Math.max(1L, properties.getDefaultWindowSeconds()));
    }

    private static boolean matches(RateLimitProperties.Rule rule, String path) {
        if (rule.getPaths() == null || rule.getPaths().isEmpty() || path == null) {
            return false;
        }
        for (String pattern : rule.getPaths()) {
            if (pattern != null && PATH_MATCHER.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    private static RateLimitDimension dimensionOf(RateLimitProperties.Rule rule, boolean authenticated) {
        RateLimitDimension dimension = rule.getDimension();
        if (dimension == null || dimension == RateLimitDimension.AUTO) {
            return authenticated ? RateLimitDimension.USER : RateLimitDimension.IP;
        }
        return dimension;
    }

    /** 解析结果：规则名 + 实际生效维度 + 限额 + 窗口 */
    public record Decision(String ruleName, RateLimitDimension dimension, int limit, long windowSeconds) {
    }
}
