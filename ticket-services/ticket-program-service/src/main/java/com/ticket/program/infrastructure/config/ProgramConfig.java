package com.ticket.program.infrastructure.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.program.infrastructure.cache.CacheEvictionListener;
import com.ticket.program.infrastructure.cache.ProgramListCacheKey;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.time.Duration;
import java.util.List;

/**
 * 节目服务基础设施配置：本地缓存、Lua 脚本、缓存失效订阅。
 * Lua 用 DefaultRedisScript 从 classpath 加载，避免在 Java 里拼接脚本字符串。
 */
@Configuration
@EnableConfigurationProperties({ProgramProperties.class, ProgramSearchProperties.class})
public class ProgramConfig {

    @Bean
    public Cache<Long, ProgramDTO> programDetailLocalCache(ProgramProperties properties) {
        return Caffeine.newBuilder().
                maximumSize(properties.getLocalCacheMaxSize()).
                expireAfterWrite(Duration.ofMinutes(Math.max(properties.getLocalCacheMinutes(), 1))).
                build();
    }

    @Bean
    public Cache<Long, List<TicketCategoryDTO>> programCategoriesLocalCache(ProgramProperties properties) {
        return Caffeine.newBuilder().
                maximumSize(properties.getLocalCacheMaxSize()).
                expireAfterWrite(Duration.ofMinutes(Math.max(properties.getCategoriesLocalCacheMinutes(), 1))).
                build();
    }

    @Bean
    public Cache<ProgramListCacheKey, PageResult<ProgramDTO>> programListLocalCache(ProgramProperties properties) {
        return Caffeine.newBuilder().
                maximumSize(properties.getListCacheMaxSize()).
                expireAfterWrite(Duration.ofSeconds(Math.max(properties.getListCacheSeconds(), 1))).
                build();
    }

    /**
     * 缓存失效订阅容器：管理端写库后由写实例 Pub/Sub 广播节目 ID，各实例清本机 L1。
     * 容器只订阅一个频道，消息体很小；Redis 不可用时容器会自行重连，不影响启动。
     */
    @Bean
    public RedisMessageListenerContainer cacheEvictionContainer(RedisConnectionFactory connectionFactory,
                                                               CacheEvictionListener listener,
                                                               ProgramProperties properties) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(listener, new ChannelTopic(properties.getCacheEvictChannel()));
        return container;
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

    @Bean
    public DefaultRedisScript<Long> bloomAddScript() {
        return buildLongScript("lua/bloom_add.lua");
    }

    @Bean
    public DefaultRedisScript<Long> bloomCheckScript() {
        return buildLongScript("lua/bloom_check.lua");
    }

    private DefaultRedisScript<Long> buildLongScript(String location) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(location));
        script.setResultType(Long.class);
        return script;
    }
}
