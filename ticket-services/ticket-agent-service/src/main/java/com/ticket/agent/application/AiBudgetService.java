package com.ticket.agent.application;

import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.application.cache.AgentKvStoreException;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * AI 用量预算：按用户自然日与会话分别累计 token。80% 告警，100% 由编排层降级规则离线回答。
 * 缓存不可用时 fail-open，避免预算存储故障阻断正常对话；告警/耗尽通过日志与 metric 暴露。
 */
@Service
public class AiBudgetService {

    private static final Logger log = LoggerFactory.getLogger(AiBudgetService.class);

    private static final String USER_PREFIX = "ticket:agent:budget:user:";

    private static final String SESSION_PREFIX = "ticket:agent:budget:session:";

    private final AgentKvStore kvStore;

    private final AgentAiProperties properties;

    public AiBudgetService(AgentKvStore kvStore, AgentAiProperties properties) {
        this.kvStore = kvStore;
        this.properties = properties;
    }

    public BudgetDecision check(Long userId, String chatId) {
        AgentAiProperties.BudgetSpec spec = properties.getBudget();
        if (!spec.isEnabled()) {
            return BudgetDecision.allowed();
        }
        long userUsed = read(userKey(userId));
        long sessionUsed = read(sessionKey(chatId));
        long userLimit = Math.max(1L, spec.getUserDailyTokens());
        long sessionLimit = Math.max(1L, spec.getSessionTokens());
        boolean exhausted = userUsed >= userLimit || sessionUsed >= sessionLimit;
        double warningRatio = Math.min(Math.max(spec.getWarningRatio(), 0D), 1D);
        boolean warning = userUsed >= userLimit * warningRatio || sessionUsed >= sessionLimit * warningRatio;
        return new BudgetDecision(exhausted, warning, userUsed, sessionUsed, userLimit, sessionLimit);
    }

    public void record(Long userId, String chatId, int tokens) {
        if (tokens <= 0 || !properties.getBudget().isEnabled()) {
            return;
        }
        try {
            kvStore.increment(userKey(userId), tokens, userTtl());
            kvStore.increment(sessionKey(chatId), tokens, sessionTtl());
        } catch (AgentKvStoreException e) {
            log.warn("预算计数不可用，本次用量未扣减 userId={} chatId={}", userId, chatId, e);
        }
    }

    private long read(String key) {
        try {
            return kvStore.get(key).map(this::parse).orElse(0L);
        } catch (AgentKvStoreException e) {
            log.warn("读取预算计数失败，按 0 处理 key={}", key, e);
            return 0L;
        }
    }

    private long parse(String value) {
        try {
            return Math.max(0L, Long.parseLong(value));
        } catch (NumberFormatException e) {
            log.warn("预算计数格式异常，按 0 处理 value={}", value);
            return 0L;
        }
    }

    private String userKey(Long userId) {
        return USER_PREFIX + userId + ":" + LocalDate.now();
    }

    private String sessionKey(String chatId) {
        return SESSION_PREFIX + chatId;
    }

    private Duration userTtl() {
        LocalDateTime nextDay = LocalDate.now().plusDays(1).atStartOfDay();
        Duration ttl = Duration.between(LocalDateTime.now(), nextDay);
        return ttl.isNegative() || ttl.isZero() ? Duration.ofMinutes(1) : ttl;
    }

    private Duration sessionTtl() {
        return Duration.ofMinutes(Math.max(1L, properties.getBudget().getSessionTtlMinutes()));
    }

    public record BudgetDecision(boolean exhausted, boolean warning, long userUsed, long sessionUsed,
                                 long userLimit, long sessionLimit) {

        public static BudgetDecision allowed() {
            return new BudgetDecision(false, false, 0L, 0L, 0L, 0L);
        }
    }
}
