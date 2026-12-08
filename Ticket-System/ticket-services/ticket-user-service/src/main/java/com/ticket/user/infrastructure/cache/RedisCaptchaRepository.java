package com.ticket.user.infrastructure.cache;

import com.ticket.user.domain.repository.CaptchaRepository;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;

/**
 * 基于 Redis 的图形验证码存储。60 秒过期，一次性使用。
 */
@Repository
public class RedisCaptchaRepository implements CaptchaRepository {

    private static final String CAPTCHA_KEY_PREFIX = "ticket:user:captcha:";

    private final StringRedisTemplate redisTemplate;

    public RedisCaptchaRepository(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void save(String captchaId, String code, Duration ttl) {
        redisTemplate.opsForValue().set(CAPTCHA_KEY_PREFIX + captchaId, code, ttl);
    }

    @Override
    public boolean verifyAndRemove(String captchaId, String code) {
        String key = CAPTCHA_KEY_PREFIX + captchaId;
        String saved = redisTemplate.opsForValue().get(key);
        // 无论校验成功与否都删除：防止同一个验证码被反复尝试（4 位字符可被枚举）
        redisTemplate.delete(key);
        return saved != null && saved.equalsIgnoreCase(code);
    }
}
