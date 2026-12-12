package com.ticket.user.infrastructure.cache;

import com.ticket.user.domain.repository.LoginSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Redis 的登录会话与失败计数。
 * <p>
 * 会话保存 JWT（TTL 与 JWT 一致），登出立即删除，网关可选校验以支持强制下线。
 * 失败计数固定窗口 15 分钟：第 5 次失败后锁定，到期自动解锁，无需人工干预。
 * 计数 key 使用“登录账号”而不是手机号：邮箱登录也复用同一套锁定逻辑，两种账号互不影响。
 * </p>
 */
@Repository
public class RedisLoginSessionRepository implements LoginSessionRepository {

    private static final Logger log = LoggerFactory.getLogger(RedisLoginSessionRepository.class);

    private static final String SESSION_KEY_PREFIX = "ticket:user:login:";
    private static final String FAILURE_KEY_PREFIX = "ticket:user:login:fail:";
    private static final Duration FAILURE_TTL = Duration.ofMinutes(15);

    private final StringRedisTemplate redisTemplate;

    public RedisLoginSessionRepository(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void saveSession(Long userId, String token, Duration ttl) {
        redisTemplate.opsForValue().set(SESSION_KEY_PREFIX + userId, token, ttl);
    }

    @Override
    public void deleteSession(Long userId) {
        redisTemplate.delete(SESSION_KEY_PREFIX + userId);
    }

    @Override
    public int incrementFailure(String account) {
        String key = FAILURE_KEY_PREFIX + account;
        // Redis INCR 对不存在的键会先建键再返回 1，返回值框架保证非空；失败时直接抛 DataAccessException 由全局异常兜底
        Long count = redisTemplate.opsForValue().increment(key);
        if (count == 1L) {
            // 计数键首次出现时设置窗口，后续自增不会刷新窗口，保证 15 分钟后自动解锁
            redisTemplate.expire(key, FAILURE_TTL.toSeconds(), TimeUnit.SECONDS);
        }
        return count.intValue();
    }

    @Override
    public int getFailureCount(String account) {
        String value = redisTemplate.opsForValue().get(FAILURE_KEY_PREFIX + account);
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            // 脏数据按 0 处理并覆盖，避免用户被永久锁定；告警便于定位是谁写入了非数字值
            log.warn("登录失败计数脏数据，已重置 account={}", account);
            redisTemplate.delete(FAILURE_KEY_PREFIX + account);
            return 0;
        }
    }

    @Override
    public void clearFailure(String account) {
        redisTemplate.delete(FAILURE_KEY_PREFIX + account);
    }
}
