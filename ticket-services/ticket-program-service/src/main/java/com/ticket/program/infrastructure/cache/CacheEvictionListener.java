package com.ticket.program.infrastructure.cache;

import com.ticket.program.domain.repository.ProgramCacheRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * 缓存失效广播监听器。
 * <p>
 * 多实例部署时，管理端在 A 实例改节目，只会删掉 Redis（L2）和本机 Caffeine（L1）；
 * B/C 实例的 L1 仍是旧值。这里订阅 Redis Pub/Sub，收到广播后只清本机 L1，
 * 由写实例负责删 L2，从而把「本地缓存最多脏一个 pub/sub 往返」收敛到毫秒级。
 * </p>
 * 消息格式：{@code program:{id}}，只广播 ID，不广播数据，避免大对象在频道里传输。
 */
@Component
public class CacheEvictionListener implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(CacheEvictionListener.class);

    static final String MESSAGE_PREFIX = "program:";

    private final ProgramCacheRepository programCacheRepository;

    public CacheEvictionListener(ProgramCacheRepository programCacheRepository) {
        this.programCacheRepository = programCacheRepository;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String payload = new String(message.getBody(), StandardCharsets.UTF_8);
        try {
            parse(payload).ifPresentOrElse(programId -> {
                programCacheRepository.evictLocal(programId);
                log.debug("已清理本机节目缓存 programId={}", programId);
            }, () -> log.warn("忽略无法解析的缓存失效消息 payload={}", payload));
        } catch (RuntimeException e) {
            // 监听线程抛异常会中断后续消息处理，这里只记录
            log.warn("处理缓存失效消息失败 payload={}", payload, e);
        }
    }

    /** 把 {@code program:{id}} 消息解析成节目 ID；前缀不匹配或 ID 不是数字时返回空，由调用方告警跳过 */
    static Optional<Long> parse(String payload) {
        if (payload == null || !payload.startsWith(MESSAGE_PREFIX)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.parseLong(payload.substring(MESSAGE_PREFIX.length())));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
