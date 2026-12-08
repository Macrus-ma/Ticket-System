package com.ticket.common.redis.script;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Lua 脚本执行器。库存扣减、状态迁移等需要原子性的操作统一走这里，业务层不直接拼 Redis 命令。
 */
@Component
public class RedisScriptExecutor {

    private final StringRedisTemplate stringRedisTemplate;

    public RedisScriptExecutor(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
        return stringRedisTemplate.execute(script, keys, args);
    }
}
