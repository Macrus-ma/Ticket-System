package com.ticket.user.infrastructure.cache;

import com.ticket.common.core.exception.ServiceUnavailableException;
import com.ticket.common.security.jwt.LoginSessions;
import com.ticket.user.domain.repository.LoginSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 基于 Redis 的登录会话与失败计数。
 * <p>
 * 会话保存签发时的用户版本，TTL 与 JWT 一致。
 * 失败计数固定窗口 15 分钟：第 5 次失败后锁定，到期自动解锁，无需人工干预。
 * 计数 key 使用“登录账号”而不是手机号：邮箱登录也复用同一套锁定逻辑，两种账号互不影响。
 * </p>
 */
@Repository
public class RedisLoginSessionRepository implements LoginSessionRepository {

    private static final Logger log = LoggerFactory.getLogger(RedisLoginSessionRepository.class);

    private static final RedisScript<Long> CREATE_SESSION = RedisScript.of("""
            local generation = redis.call('GET', KEYS[1])
            if not generation then
                generation = ARGV[1]
                redis.call('SET', KEYS[1], generation, 'PX', ARGV[2])
            elseif redis.call('PTTL', KEYS[1]) < tonumber(ARGV[2]) then
                redis.call('PEXPIRE', KEYS[1], ARGV[2])
            end
            redis.call('SET', KEYS[2], generation, 'PX', ARGV[2])
            return 1
            """, Long.class);
    private static final RedisScript<Long> INCREMENT_FAILURES = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return count
            """, Long.class);
    private static final String FAILURE_KEY_PREFIX = "ticket:user:login:fail:";
    private static final Duration FAILURE_TTL = Duration.ofMinutes(15);

    private final StringRedisTemplate redisTemplate;

    public RedisLoginSessionRepository(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void saveSession(Long userId, String sessionId, Duration ttl) {
        execute(() -> redisTemplate.execute(CREATE_SESSION, List.of(LoginSessions.generationKey(userId),
                LoginSessions.sessionKey(userId, sessionId)), UUID.randomUUID().toString(), Long.toString(ttl.toMillis())));
    }

    @Override
    public void deleteSession(Long userId, String sessionId) {
        execute(() -> redisTemplate.delete(LoginSessions.sessionKey(userId, sessionId)));
    }

    @Override
    public void revokeAll(Long userId) {
        execute(() -> redisTemplate.delete(LoginSessions.generationKey(userId)));
    }

    @Override
    public int incrementFailure(String account) {
        Long count = execute(() -> redisTemplate.execute(INCREMENT_FAILURES, List.of(FAILURE_KEY_PREFIX + account),
                Long.toString(FAILURE_TTL.toMillis())));
        return count.intValue();
    }

    @Override
    public int getFailureCount(String account) {
        String value = execute(() -> redisTemplate.opsForValue().get(FAILURE_KEY_PREFIX + account));
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            // 脏数据重置为 0，避免用户被永久锁定。
            log.warn("登录失败计数值无效，已重置");
            execute(() -> redisTemplate.delete(FAILURE_KEY_PREFIX + account));
            return 0;
        }
    }

    @Override
    public void clearFailure(String account) {
        execute(() -> redisTemplate.delete(FAILURE_KEY_PREFIX + account));
    }

    private <T> T execute(Supplier<T> command) {
        try {
            return command.get();
        } catch (DataAccessException e) {
            log.warn("登录会话存储不可用 exception={}", e.getClass().getSimpleName());
            throw new ServiceUnavailableException("会话服务暂不可用，请稍后重试");
        }
    }
}
