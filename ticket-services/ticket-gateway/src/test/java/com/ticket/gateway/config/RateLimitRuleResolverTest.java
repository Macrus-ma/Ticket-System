package com.ticket.gateway.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 限流规则解析单测：路径匹配顺序、维度选择、默认规则回退。
 */
class RateLimitRuleResolverTest {

    private RateLimitProperties properties() {
        RateLimitProperties properties = new RateLimitProperties();
        properties.setDefaultLimit(120);
        properties.setDefaultWindowSeconds(60);

        RateLimitProperties.Rule auth = new RateLimitProperties.Rule();
        auth.setName("auth");
        auth.setPaths(List.of("/api/user/auth/login", "/api/user/auth/register"));
        auth.setDimension(RateLimitDimension.IP);
        auth.setLimit(10);
        auth.setWindowSeconds(60);

        RateLimitProperties.Rule admin = new RateLimitProperties.Rule();
        admin.setName("admin");
        admin.setPaths(List.of("/api/*/admin/**"));
        admin.setDimension(RateLimitDimension.USER);
        admin.setLimit(30);
        admin.setWindowSeconds(60);

        RateLimitProperties.Rule program = new RateLimitProperties.Rule();
        program.setName("program-read");
        program.setPaths(List.of("/api/program/**"));
        program.setDimension(RateLimitDimension.AUTO);
        program.setLimit(300);
        program.setWindowSeconds(60);

        properties.setRules(List.of(auth, admin, program));
        return properties;
    }

    @Test
    @DisplayName("登录接口按 IP 维度限流")
    void shouldMatchAuthRuleByIp() {
        RateLimitRuleResolver.Decision decision = RateLimitRuleResolver.resolve(
                properties(), "/api/user/auth/login", false);

        assertThat(decision.ruleName()).isEqualTo("auth");
        assertThat(decision.dimension()).isEqualTo(RateLimitDimension.IP);
        assertThat(decision.limit()).isEqualTo(10);
    }

    @Test
    @DisplayName("管理端路径先于节目查询规则命中，按用户维度限流")
    void shouldPreferAdminRuleBeforeProgramRule() {
        RateLimitRuleResolver.Decision decision = RateLimitRuleResolver.resolve(
                properties(), "/api/program/admin/programs/1", true);

        assertThat(decision.ruleName()).isEqualTo("admin");
        assertThat(decision.dimension()).isEqualTo(RateLimitDimension.USER);
        assertThat(decision.limit()).isEqualTo(30);
    }

    @Test
    @DisplayName("AUTO 维度：已登录按用户，未登录按 IP")
    void shouldResolveAutoDimension() {
        RateLimitRuleResolver.Decision loggedIn = RateLimitRuleResolver.resolve(
                properties(), "/api/program/programs", true);
        RateLimitRuleResolver.Decision anonymous = RateLimitRuleResolver.resolve(
                properties(), "/api/program/programs", false);

        assertThat(loggedIn.ruleName()).isEqualTo("program-read");
        assertThat(loggedIn.dimension()).isEqualTo(RateLimitDimension.USER);
        assertThat(anonymous.dimension()).isEqualTo(RateLimitDimension.IP);
    }

    @Test
    @DisplayName("未命中任何规则时使用默认规则，维度随登录状态")
    void shouldFallbackToDefaultRule() {
        RateLimitRuleResolver.Decision decision = RateLimitRuleResolver.resolve(
                properties(), "/api/unknown/path", false);

        assertThat(decision.ruleName()).isEqualTo("default");
        assertThat(decision.dimension()).isEqualTo(RateLimitDimension.IP);
        assertThat(decision.limit()).isEqualTo(120);
        assertThat(decision.windowSeconds()).isEqualTo(60);
    }

    @Test
    @DisplayName("空规则列表也不会抛异常")
    void shouldHandleEmptyRules() {
        RateLimitProperties empty = new RateLimitProperties();
        RateLimitRuleResolver.Decision decision = RateLimitRuleResolver.resolve(empty, "/anything", true);

        assertThat(decision.ruleName()).isEqualTo("default");
        assertThat(decision.dimension()).isEqualTo(RateLimitDimension.USER);
    }
}
