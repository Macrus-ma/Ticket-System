package com.ticket.program.infrastructure.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.api.program.dto.ProgramDTO;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.List;

/**
 * 节目服务基础设施配置：本地缓存与 Lua 脚本。
 * Lua 用 DefaultRedisScript 从 classpath 加载，避免在 Java 里拼接脚本字符串。
 */
@Configuration
@EnableConfigurationProperties({ProgramProperties.class, ProgramSearchProperties.class})
public class ProgramConfig {

    @Bean
    public Cache<Long, ProgramDTO> programDetailLocalCache(ProgramProperties properties) {
        return Caffeine.newBuilder()
                .maximumSize(properties.getLocalCacheMaxSize())
                .expireAfterWrite(Duration.ofMinutes(Math.max(properties.getLocalCacheMinutes(), 1)))
                .build();
    }

    @Bean
    public DefaultRedisScript<Long> stockDeductScript() {
        return buildLongScript("lua/stock_deduct.lua");
    }

    @Bean
    public DefaultRedisScript<Long> stockReleaseScript() {
        return buildLongScript("lua/stock_release.lua");
    }

    @Bean
    public DefaultRedisScript<List> seatDeductScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/seat_deduct.lua"));
        script.setResultType(List.class);
        return script;
    }

    @Bean
    public DefaultRedisScript<Long> seatConfirmScript() {
        return buildLongScript("lua/seat_confirm.lua");
    }

    @Bean
    public DefaultRedisScript<Long> seatReleaseScript() {
        return buildLongScript("lua/seat_release.lua");
    }

    private DefaultRedisScript<Long> buildLongScript(String location) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(location));
        script.setResultType(Long.class);
        return script;
    }
}
