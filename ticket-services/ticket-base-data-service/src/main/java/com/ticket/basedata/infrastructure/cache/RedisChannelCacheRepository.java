package com.ticket.basedata.infrastructure.cache;

import com.ticket.basedata.domain.model.Channel;
import com.ticket.basedata.domain.model.ChannelCacheEntry;
import com.ticket.basedata.domain.repository.ChannelCacheRepository;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 渠道验签缓存的 Redis 实现：Hash，key 固定 ticket:basedata:channel，field=code，value=渠道 JSON。
 * <p>
 * 为什么用 Hash 而不是每个渠道一个 String key：网关每次请求都要按 code 精确取一个渠道，
 * Hash 的 field 查询是 O(1)，并且运营调整渠道后只需改单个 field；整体 key 也便于在 Redis
 * 里一眼看到“当前有哪些启用渠道”。
 * </p>
 * <p>
 * 该缓存是网关验签的唯一数据源，写失败会直接抛给调用方（管理端写库事务回滚、启动预热记录告警），
 * 不做“失败也返回成功”的降级，避免出现管理端与网关状态不一致的安全问题。
 * </p>
 */
@Repository
public class RedisChannelCacheRepository implements ChannelCacheRepository {

    /**
     * 与网关 application.yml 的 ticket.gateway.signature.channel-cache-key 保持一致。
     * 固定常量而不是读配置：两个服务共用同一份缓存契约，常量能避免配置漂移时静默失联。
     */
    private static final String CHANNEL_CACHE_KEY = "ticket:basedata:channel";

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    private final StringRedisTemplate redisTemplate;

    public RedisChannelCacheRepository(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void put(Channel channel) {
        redisTemplate.opsForHash().put(CHANNEL_CACHE_KEY, channel.code(),
                JSON_MAPPER.writeValueAsString(ChannelCacheEntry.from(channel)));
    }

    @Override
    public void remove(String code) {
        redisTemplate.opsForHash().delete(CHANNEL_CACHE_KEY, code);
    }

    @Override
    public void syncEnabled(List<Channel> channels) {
        Map<String, String> entries = new LinkedHashMap<>();
        for (Channel channel : channels) {
            if (channel != null && channel.isEnabled()) {
                entries.put(channel.code(), JSON_MAPPER.writeValueAsString(ChannelCacheEntry.from(channel)));
            }
        }
        // 先删整个 key 再写入，保证禁用/删除的渠道不会以历史 field 残留；
        // 预热发生在启动阶段，网关此时尚未承载流量，短暂空窗可接受。
        redisTemplate.delete(CHANNEL_CACHE_KEY);
        if (!entries.isEmpty()) {
            redisTemplate.opsForHash().putAll(CHANNEL_CACHE_KEY, entries);
        }
    }
}
