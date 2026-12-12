package com.ticket.user.infrastructure.cache;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.user.domain.model.ChannelInfo;
import com.ticket.user.domain.repository.ChannelCacheReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;

/**
 * 渠道缓存读取实现：读 base-data 维护的 Redis Hash。
 * <p>
 * key 与 field 的约定见 base-data 的 RedisChannelCacheRepository：
 * key 固定 {@code ticket:basedata:channel}，field=渠道 code，value=渠道 JSON。
 * 这里用常量而不是配置项，避免两个服务配置漂移后静默读不到渠道。
 * </p>
 */
@Repository
public class RedisChannelCacheReader implements ChannelCacheReader {

    private static final Logger log = LoggerFactory.getLogger(RedisChannelCacheReader.class);

    private static final String CHANNEL_CACHE_KEY = "ticket:basedata:channel";

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    private final StringRedisTemplate redisTemplate;

    public RedisChannelCacheReader(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public Optional<ChannelInfo> findEnabled(String channelCode) {
        if (channelCode == null || channelCode.isBlank()) {
            return Optional.empty();
        }
        String normalizedCode = channelCode.trim();
        // 显式指定 Hash 的 key/value 泛型，否则链式推断会把 value 推成 Object
        String json;
        try {
            json = redisTemplate.<String, String>opsForHash().get(CHANNEL_CACHE_KEY, normalizedCode);
        } catch (RuntimeException e) {
            // 缓存不可用属于基础设施故障：不能当作“渠道不存在”返回 403，否则会误导渠道方排查方向
            log.error("渠道缓存读取失败 channelCode={}", normalizedCode, e);
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "渠道校验暂不可用，请稍后重试");
        }
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            ChannelInfo channel = JSON_MAPPER.readValue(json, ChannelInfo.class);
            if (channel == null || !channel.isEnabled()) {
                // 缓存里出现禁用渠道说明 base-data 同步链路异常，按不可用处理更安全
                log.warn("渠道缓存状态不是启用，按不可用处理 channelCode={}", normalizedCode);
                return Optional.empty();
            }
            return Optional.of(channel);
        } catch (RuntimeException e) {
            // 脏数据按不可用处理：渠道登录宁可拒绝，也不放行身份不明的来源
            log.warn("渠道缓存反序列化失败，按不可用处理 channelCode={}", normalizedCode, e);
            return Optional.empty();
        }
    }
}
