package com.ticket.gateway.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 网关限流配置。
 * <p>
 * 规则化目标：把「哪个路径、按什么维度、多少 QPS、多长窗口」从代码里挪到配置里，
 * 运营调整规则不需要改代码重新发版。匹配顺序即规则声明顺序，第一条命中的规则生效，
 * 都没命中时使用默认规则。
 * </p>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.gateway.rate-limit")
public class RateLimitProperties {

    /** 总开关；关闭后网关不限流 */
    private boolean enabled = true;

    /** Redis 不可用时的策略：true=放行（可用性优先），false=拒绝（安全优先） */
    private boolean failOpen = true;

    /** 默认规则：未命中任何自定义路径时使用 */
    private int defaultLimit = 120;

    private long defaultWindowSeconds = 60;

    /** 自定义规则，按声明顺序匹配 */
    private List<Rule> rules = new ArrayList<>();

    @Getter
    @Setter
    public static class Rule {

        /** 规则名，会拼进 Redis key，便于按规则维度和排查问题 */
        private String name;

        /** Ant 风格路径，例如 /api/user/auth/**、/api/order/** */
        private List<String> paths = new ArrayList<>();

        private RateLimitDimension dimension = RateLimitDimension.AUTO;

        /** 窗口内允许的请求数 */
        private int limit = 100;

        /** 窗口长度（秒） */
        private long windowSeconds = 60;
    }
}
