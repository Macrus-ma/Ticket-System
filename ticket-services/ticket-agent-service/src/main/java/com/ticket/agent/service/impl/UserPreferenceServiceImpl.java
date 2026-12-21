package com.ticket.agent.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.cache.AgentKvStore;
import com.ticket.agent.cache.AgentKvStoreException;
import com.ticket.agent.config.AgentMemoryProperties;
import com.ticket.agent.entity.UserPreference;
import com.ticket.agent.service.UserPreferenceService;
import com.ticket.agent.vo.PreferenceResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 用户显式偏好用例：按 userId 维度整键保存 JSON 列表（id/content/expiresAt），默认整键 TTL 7 天，
 * 写入时刷新整键 TTL；每条偏好自带 expiresAt，读取时过滤过期项。KV/JSON 异常转为可读业务异常。
 * 这里只维护用户主动填写的内容，不涉及模型推断画像。
 */
@Service
@RequiredArgsConstructor
public class UserPreferenceServiceImpl implements UserPreferenceService {

    private static final Logger log = LoggerFactory.getLogger(UserPreferenceServiceImpl.class);

    private static final String KEY_PREFIX = "ticket:agent:preference:";

    private static final int MAX_CAS_ATTEMPTS = 20;

    private static final TypeReference<List<UserPreference>> PREFERENCE_LIST_TYPE = new TypeReference<>() {
    };

    private final AgentKvStore agentKvStore;

    private final AgentMemoryProperties properties;

    private final ObjectMapper objectMapper;

    @Override
    public List<PreferenceResponse> list(Long userId) {
        return loadActive(userId).stream().map(this::toResponse).toList();
    }

    @Override
    public PreferenceResponse add(Long userId, String content) {
        String normalized = normalizeContent(content);
        UserPreference created = new UserPreference(
                UUID.randomUUID().toString().replace("-", ""),
                normalized,
                System.currentTimeMillis() + ttl().toMillis());
        for (int attempt = 0; attempt < MAX_CAS_ATTEMPTS; attempt++) {
            String raw = readStored(userId);
            List<UserPreference> current = new ArrayList<>(parseActive(raw, userId));
            if (current.size() >= maxPreferences()) {
                throw new BusinessException(ResultCode.CONFLICT,
                        "最多保留 " + maxPreferences() + " 条偏好，请先删除部分后再添加");
            }
            current.add(created);
            if (replace(userId, raw, current)) {
                return toResponse(created);
            }
        }
        throw new BusinessException(ResultCode.CONFLICT, "偏好并发更新冲突，请稍后重试");
    }

    @Override
    public void delete(Long userId, String preferenceId) {
        if (preferenceId == null || preferenceId.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "偏好编号不能为空");
        }
        for (int attempt = 0; attempt < MAX_CAS_ATTEMPTS; attempt++) {
            String raw = readStored(userId);
            List<UserPreference> current = new ArrayList<>(parseActive(raw, userId));
            if (!current.removeIf(item -> preferenceId.equals(item.id()))) {
                throw new BusinessException(ResultCode.NOT_FOUND, "偏好不存在或已过期");
            }
            if (current.isEmpty() ? deleteStored(userId, raw) : replace(userId, raw, current)) {
                return;
            }
        }
        throw new BusinessException(ResultCode.CONFLICT, "偏好并发更新冲突，请稍后重试");
    }

    private List<UserPreference> loadActive(Long userId) {
        return parseActive(readStored(userId), userId);
    }

    private String readStored(Long userId) {
        try {
            return agentKvStore.get(key(userId)).orElse(null);
        } catch (AgentKvStoreException e) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "偏好存储暂时不可用，请稍后重试");
        }
    }

    private List<UserPreference> parseActive(String raw, Long userId) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<UserPreference> stored;
        try {
            stored = objectMapper.readValue(raw, PREFERENCE_LIST_TYPE);
        } catch (JsonProcessingException e) {
            // 偏好是临时记忆：损坏数据按空列表处理，下一次写入会覆盖损坏值，不能把接口打成 500
            log.warn("读取用户偏好失败，忽略损坏数据 userId={}", userId);
            return List.of();
        }
        if (stored == null) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        return stored.stream().
                filter(Objects::nonNull).
                filter(item -> item.id() != null && !item.id().isBlank()).
                filter(item -> item.content() != null && !item.content().isBlank()).
                filter(item -> item.expiresAt() > now).
                toList();
    }

    private boolean replace(Long userId, String expectedRaw, List<UserPreference> preferences) {
        try {
            String json = objectMapper.writeValueAsString(preferences);
            return agentKvStore.compareAndSet(key(userId), expectedRaw, json, ttl());
        } catch (JsonProcessingException e) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "偏好保存失败，请稍后重试");
        } catch (AgentKvStoreException e) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "偏好存储暂时不可用，请稍后重试");
        }
    }

    private boolean deleteStored(Long userId, String expectedRaw) {
        try {
            return agentKvStore.compareAndDelete(key(userId), expectedRaw);
        } catch (AgentKvStoreException e) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "偏好存储暂时不可用，请稍后重试");
        }
    }

    private String normalizeContent(String content) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "偏好内容不能为空");
        }
        String normalized = content.trim();
        int maxLength = maxPreferenceLength();
        if (normalized.length() > maxLength) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "偏好内容不能超过 " + maxLength + " 字");
        }
        return normalized;
    }

    private PreferenceResponse toResponse(UserPreference preference) {
        LocalDateTime expiresAt = Instant.ofEpochMilli(preference.expiresAt()).
                atZone(ZoneId.systemDefault()).
                toLocalDateTime();
        return new PreferenceResponse(preference.id(), preference.content(), expiresAt);
    }

    private Duration ttl() {
        return Duration.ofDays(Math.max(1L, properties.getPreferenceTtlDays()));
    }

    private int maxPreferences() {
        return Math.max(1, properties.getMaxPreferences());
    }

    private int maxPreferenceLength() {
        return Math.max(1, properties.getMaxPreferenceLength());
    }

    private String key(Long userId) {
        return KEY_PREFIX + userId;
    }
}
