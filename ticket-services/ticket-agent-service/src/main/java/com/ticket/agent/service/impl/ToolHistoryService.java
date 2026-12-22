package com.ticket.agent.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.ToolObservation;
import com.ticket.agent.ai.ToolObservationExtractor;
import com.ticket.agent.cache.AgentKvStore;
import com.ticket.agent.config.ToolHistoryProperties;
import com.ticket.agent.entity.ToolArchiveEntry;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.guard.EvidenceFidelity;
import com.ticket.agent.metrics.AiMetrics;
import com.ticket.agent.repository.ToolArchiveRepository;
import com.ticket.agent.tool.ToolArchiveCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * 历史工具结果归档与渐进披露。
 * <p>
 * Redis 保存脱敏详情和最近索引，MySQL 加密保存未脱敏原文用于后台运维；模型只读取脱敏详情。
 * 归档失败不影响当前工具调用和回答。
 * </p>
 */
@Service
public class ToolHistoryService {

    private static final Logger log = LoggerFactory.getLogger(ToolHistoryService.class);

    private static final String DETAIL_PREFIX = "ticket:agent:tool-result:";

    private static final String INDEX_PREFIX = "ticket:agent:tool-index:";

    private static final String DETAIL_TOOL_NAME = "getToolResultDetail";

    private static final int MAX_SUMMARY_CHARS = 160;

    private final AgentKvStore kvStore;

    private final ToolArchiveRepository repository;

    private final ToolArchiveCipher cipher;

    private final ToolHistoryProperties properties;

    private final ObjectMapper objectMapper;

    private final AiMetrics aiMetrics;

    public ToolHistoryService(AgentKvStore kvStore, ToolArchiveRepository repository,
                              ToolArchiveCipher cipher, ToolHistoryProperties properties,
                              ObjectMapper objectMapper, AiMetrics aiMetrics) {
        this.kvStore = kvStore;
        this.repository = repository;
        this.cipher = cipher;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.aiMetrics = aiMetrics;
    }

    public boolean enabled() {
        return properties.isEnabled();
    }

    /**
     * 捕获一次工具执行结果。rawResult 在脱敏前，仅用于加密归档；
     * maskedResult 可被模型阅读，存入 Redis/MySQL 脱敏字段。
     */
    public void archive(AiCallContext context, String toolName, String rawResult, String maskedResult) {
        if (!properties.isEnabled() || context == null || !StringUtils.hasText(toolName)
                || DETAIL_TOOL_NAME.equals(toolName) || context.userId() == null
                || !StringUtils.hasText(context.chatId())) {
            return;
        }
        String raw = rawResult == null ? "" : rawResult;
        String masked = maskedResult == null ? "" : maskedResult;
        ToolObservation observation = ToolObservationExtractor.extract(toolName, masked);
        String status = observation.outcome().name().toLowerCase(Locale.ROOT);
        String summary = summary(toolName, observation, masked);
        String handle = UUID.randomUUID().toString().replace("-", "");
        LocalDateTime createdAt = LocalDateTime.now();
        LocalDateTime expiresAt = createdAt.plusDays(Math.max(1, properties.getMysqlRetentionDays()));
        String encryptedRaw = encryptedRaw(raw);
        String assistantType = context.type() == null ? "" : context.type().getCode();
        ToolArchiveEntry entry = new ToolArchiveEntry(null, handle, context.userId(), context.chatId(),
                context.traceId(), assistantType, toolName, status, summary, masked,
                encryptedRaw, createdAt, expiresAt);
        archiveToMysql(entry);
        cacheDetail(entry);
        appendIndex(entry);
    }

    /** 注入模型上下文的历史紧凑索引；当前 trace 的工具结果保持原文，不进入索引。 */
    public String formatIndex(Long userId, String chatId, String traceId, AssistantType type) {
        if (!properties.isEnabled() || userId == null || !StringUtils.hasText(chatId) || type == null
                || type == AssistantType.RULE) {
            return "";
        }
        List<ToolIndexEntry> entries = loadIndex(userId, chatId);
        List<ToolIndexEntry> visible = entries.stream().
                filter(entry -> !StringUtils.hasText(traceId) || !traceId.equals(entry.traceId())).
                filter(entry -> !StringUtils.hasText(entry.assistantType())
                        || type.getCode().equals(entry.assistantType())).
                toList();
        if (visible.isEmpty()) {
            return "";
        }
        int from = Math.max(0, visible.size() - Math.max(1, properties.getMaxIndexEntries()));
        StringBuilder builder = new StringBuilder();
        for (ToolIndexEntry entry : visible.subList(from, visible.size())) {
            builder.append("- handle=").append(entry.handle()).
                    append(" tool=").append(entry.toolName()).
                    append(" status=").append(entry.status()).
                    append(" summary=").append(entry.summary()).append('\n');
        }
        return builder.toString().stripTrailing();
    }

    public Optional<ToolDetail> detail(Long userId, String chatId, String handle) {
        if (!properties.isEnabled() || userId == null || !StringUtils.hasText(chatId)
                || !StringUtils.hasText(handle)) {
            return Optional.empty();
        }
        CachedDetail cached = readCachedDetail(handle);
        if (cached != null && userId.equals(cached.userId()) && chatId.equals(cached.chatId())) {
            if (cached.expiresAt() > System.currentTimeMillis()) {
                return Optional.of(toDetail(cached));
            }
            return Optional.empty();
        }
        Optional<ToolArchiveEntry> archived = repository.findByHandle(handle);
        if (archived.isEmpty()) {
            return Optional.empty();
        }
        ToolArchiveEntry entry = archived.get();
        if (!userId.equals(entry.userId()) || !chatId.equals(entry.chatId())
                || entry.expiresAt() == null || !entry.expiresAt().isAfter(LocalDateTime.now())) {
            return Optional.empty();
        }
        return Optional.of(new ToolDetail(entry.handle(), entry.toolName(), entry.status(), entry.summary(),
                safePayload(entry.maskedPayload()), millis(entry.createdAt()), millis(entry.expiresAt())));
    }

    public int cleanupExpired() {
        if (!properties.isEnabled()) {
            return 0;
        }
        return repository.deleteExpired(LocalDateTime.now());
    }

    private void archiveToMysql(ToolArchiveEntry entry) {
        RuntimeException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                repository.save(entry);
                aiMetrics.toolArchive("mysql", "success");
                return;
            } catch (RuntimeException e) {
                last = e;
            }
        }
        log.warn("工具结果归档写入 MySQL 失败 handle={} tool={}", entry.handle(), entry.toolName(), last);
        aiMetrics.toolArchive("mysql", "failed");
    }

    private void cacheDetail(ToolArchiveEntry entry) {
        CachedDetail cached = new CachedDetail(entry.handle(), entry.userId(), entry.chatId(),
                entry.toolName(), entry.status(), entry.summary(), entry.maskedPayload(),
                millis(entry.createdAt()), millis(entry.expiresAt()));
        try {
            kvStore.set(DETAIL_PREFIX + entry.handle(), objectMapper.writeValueAsString(cached),
                    Duration.ofHours(Math.max(1L, properties.getRedisTtlHours())));
            aiMetrics.toolArchive("redis", "success");
        } catch (RuntimeException | JsonProcessingException e) {
            log.warn("工具结果写入 Redis 短期缓存失败 handle={} tool={}", entry.handle(), entry.toolName(), e);
            aiMetrics.toolArchive("redis", "failed");
        }
    }

    private void appendIndex(ToolArchiveEntry entry) {
        String key = indexKey(entry.userId(), entry.chatId());
        ToolIndexEntry item = new ToolIndexEntry(entry.handle(), entry.toolName(), entry.status(),
                entry.summary(), entry.traceId(), entry.assistantType(),
                millis(entry.createdAt()), millis(entry.expiresAt()));
        Duration ttl = Duration.ofHours(Math.max(1L, properties.getRedisTtlHours()));
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Optional<String> current = kvStore.get(key);
                List<ToolIndexEntry> entries = current.map(this::parseIndex).orElseGet(ArrayList::new);
                entries.add(item);
                if (entries.size() > Math.max(1, properties.getMaxIndexEntries())) {
                    entries = new ArrayList<>(entries.subList(
                            entries.size() - Math.max(1, properties.getMaxIndexEntries()), entries.size()));
                }
                String json = objectMapper.writeValueAsString(entries);
                boolean saved = current.isEmpty()
                        ? kvStore.setIfAbsent(key, json, ttl)
                        : kvStore.compareAndSet(key, current.get(), json, ttl);
                if (saved) {
                    aiMetrics.toolArchive("index", "success");
                    return;
                }
            } catch (RuntimeException | JsonProcessingException e) {
                log.warn("工具结果索引写入 Redis 失败 chatId={} handle={}", entry.chatId(), entry.handle(), e);
                aiMetrics.toolArchive("index", "failed");
                return;
            }
        }
        aiMetrics.toolArchive("index", "conflict");
    }

    private List<ToolIndexEntry> loadIndex(Long userId, String chatId) {
        try {
            Optional<String> cached = kvStore.get(indexKey(userId, chatId));
            if (cached.isPresent()) {
                return parseIndex(cached.get());
            }
        } catch (RuntimeException e) {
            log.warn("读取工具结果索引失败，尝试 MySQL 归档 chatId={}", chatId, e);
        }
        try {
            List<ToolArchiveEntry> rows = repository.findRecentByChat(userId, chatId,
                    Math.max(1, properties.getMaxIndexEntries()));
            return rows.stream().map(entry -> new ToolIndexEntry(entry.handle(), entry.toolName(),
                    entry.status(), entry.summary(), entry.traceId(), entry.assistantType(),
                    millis(entry.createdAt()), millis(entry.expiresAt()))).toList();
        } catch (RuntimeException e) {
            log.warn("读取工具结果 MySQL 索引失败 chatId={}", chatId, e);
            return List.of();
        }
    }

    private CachedDetail readCachedDetail(String handle) {
        try {
            Optional<String> value = kvStore.get(DETAIL_PREFIX + handle);
            if (value.isEmpty()) {
                return null;
            }
            return objectMapper.readValue(value.get(), CachedDetail.class);
        } catch (RuntimeException | JsonProcessingException e) {
            log.warn("读取工具结果 Redis 详情失败 handle={}", handle, e);
            return null;
        }
    }

    private List<ToolIndexEntry> parseIndex(String json) {
        try {
            List<ToolIndexEntry> entries = objectMapper.readValue(json, new TypeReference<>() {
            });
            return entries == null ? new ArrayList<>() : new ArrayList<>(entries);
        } catch (JsonProcessingException e) {
            log.warn("工具结果索引格式损坏，忽略", e);
            return new ArrayList<>();
        }
    }

    private String encryptedRaw(String raw) {
        if (!cipher.available() || raw.isBlank()) {
            return null;
        }
        try {
            return cipher.encrypt(raw);
        } catch (RuntimeException e) {
            log.warn("工具原文加密失败，仅保留脱敏归档", e);
            aiMetrics.toolArchive("encrypt", "failed");
            return null;
        }
    }

    private String summary(String toolName, ToolObservation observation, String masked) {
        StringBuilder summary = new StringBuilder();
        if (!observation.orderNumber().isEmpty()) {
            summary.append("order=").append(observation.orderNumber()).append(' ');
        }
        if (!observation.amount().isEmpty()) {
            summary.append("amount=").append(observation.amount()).append(' ');
        }
        if (!observation.ticketCode().isEmpty()) {
            summary.append("ticket=").append(observation.ticketCode()).append(' ');
        }
        String text = masked == null ? "" : masked.replaceAll("\\s+", " ").trim();
        if (!text.isEmpty()) {
            summary.append(text);
        }
        String result = summary.toString().trim();
        if (result.length() > MAX_SUMMARY_CHARS) {
            return result.substring(0, MAX_SUMMARY_CHARS) + "…";
        }
        return result.isEmpty() ? toolName + " " + observation.outcome().name().toLowerCase(Locale.ROOT) : result;
    }

    private String safePayload(String payload) {
        return EvidenceFidelity.truncate(payload == null ? "" : payload,
                Math.max(200, properties.getMaxDetailChars()));
    }

    private ToolDetail toDetail(CachedDetail cached) {
        return new ToolDetail(cached.handle(), cached.toolName(), cached.status(), cached.summary(),
                safePayload(cached.maskedPayload()), cached.createdAt(), cached.expiresAt());
    }

    private String indexKey(Long userId, String chatId) {
        return INDEX_PREFIX + userId + ":" + chatId;
    }

    private long millis(LocalDateTime time) {
        return time == null ? 0L : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** 返回给模型的脱敏详情，不包含加密原文。 */
    public record ToolDetail(String handle, String toolName, String status, String summary,
                             String maskedPayload, long createdAt, long expiresAt) {
    }

    record CachedDetail(String handle, Long userId, String chatId, String toolName, String status,
                        String summary, String maskedPayload, long createdAt, long expiresAt) {
    }

    record ToolIndexEntry(String handle, String toolName, String status, String summary,
                          String traceId, String assistantType, long createdAt, long expiresAt) {
    }
}
