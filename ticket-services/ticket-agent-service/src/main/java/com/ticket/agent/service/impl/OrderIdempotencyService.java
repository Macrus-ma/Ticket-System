package com.ticket.agent.service.impl;

import com.ticket.agent.cache.AgentKvStore;
import com.ticket.agent.cache.AgentKvStoreException;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.exception.OrderIdempotencyUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 跨轮下单幂等键管理。
 * <p>
 * 为什么不能只在 TicketTools 实例字段里缓存 token：ChatServiceImpl 每个请求都会新建工具实例，
 * 用户隔轮追问、模型重试都会生成新 token，可能重复占座/重复下单。这里把 token 提升到会话级：
 * 同一用户、同一会话、同一购票参数（座位等价于购票人+票档+数量）稳定复用；用户明确要再买一单时
 * 才通过 {@code newOrder=true} 轮换。Redis 故障时普通下单退化为会话+参数确定性哈希，仍能防重复；
 * 显式轮换无法保证安全，按 fail-closed 拒绝，避免重复下单。
 * </p>
 */
@Service
public class OrderIdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(OrderIdempotencyService.class);

    private static final String KEY_PREFIX = "ticket:agent:order-token:";

    private final AgentKvStore kvStore;

    private final AgentAiProperties properties;

    public OrderIdempotencyService(AgentKvStore kvStore, AgentAiProperties properties) {
        this.kvStore = kvStore;
        this.properties = properties;
    }

    /**
     * 解析本次下单使用的幂等 token。
     *
     * @param newOrder 用户明确要求再下一单时为 true，轮换新 token；否则复用已有 token
     * @return token 及是否复用了已有幂等键
     */
    public ResolvedToken resolve(Long userId, String chatId, String fingerprint, boolean newOrder) {
        String key = key(userId, chatId, fingerprint);
        Duration ttl = Duration.ofMinutes(Math.max(1L, properties.getOrderIdempotency().getTtlMinutes()));
        try {
            if (newOrder) {
                String token = newToken();
                kvStore.set(key, token, ttl);
                return new ResolvedToken(token, false);
            }
            Optional<String> existing = kvStore.get(key);
            if (existing.isPresent()) {
                return new ResolvedToken(existing.get(), true);
            }
            String token = newToken();
            if (kvStore.setIfAbsent(key, token, ttl)) {
                return new ResolvedToken(token, false);
            }
            // 并发请求已抢先写入，复用胜出者的 token 才能保证只下一单
            return new ResolvedToken(kvStore.get(key).orElse(token), true);
        } catch (AgentKvStoreException e) {
            if (newOrder) {
                log.warn("Agent 缓存不可用，无法安全轮换新下单幂等键，拒绝本次再下单请求 conversationId={}", chatId, e);
                throw new OrderIdempotencyUnavailableException("下单幂等保护暂不可用，请稍后重试。", e);
            }
            log.warn("Agent 缓存不可用，下单幂等键退化为会话+参数确定性哈希 conversationId={}", chatId, e);
            return new ResolvedToken(deterministicToken(userId, chatId, fingerprint), true);
        }
    }

    /** 订单明确失败后释放 token，让用户修正条件后重试时可以创建新的下单请求。 */
    public void clear(Long userId, String chatId, String fingerprint) {
        try {
            kvStore.delete(key(userId, chatId, fingerprint));
        } catch (RuntimeException e) {
            log.warn("释放下单幂等键失败，等待自然过期 conversationId={}", chatId, e);
        }
    }

    /**
     * 购票参数指纹：购票人按 ID 排序，避免“李四, 张三”与“张三，李四”因为输入顺序产生不同 token。
     */
    public String fingerprint(Long programId, Long categoryId, List<Long> ticketUserIds) {
        String users = ticketUserIds.stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
        return programId + "|" + categoryId + "|" + users;
    }

    private String key(Long userId, String chatId, String fingerprint) {
        return KEY_PREFIX + userId + ":" + chatId + ":" + sha256(fingerprint).substring(0, 32);
    }

    private String newToken() {
        return "ai-" + java.util.UUID.randomUUID();
    }

    private String deterministicToken(Long userId, String chatId, String fingerprint) {
        return "ai-" + sha256(userId + "|" + chatId + "|" + fingerprint).substring(0, 56);
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    public record ResolvedToken(String token, boolean reused) {
    }
}
