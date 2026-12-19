package com.ticket.agent.application.confirmation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.application.cache.AgentKvStoreException;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

/**
 * 确认单的短期存储：Redis + JSON，TTL 见 ticket.ai.confirmation.ttl-minutes。
 * 单次消费用 GETDEL 保证两个并发确认请求只有一个能执行写操作。
 */
@Service
public class ConfirmationStore {

    private static final String KEY_PREFIX = "ticket:agent:confirmation:";

    private final AgentKvStore kvStore;

    private final AgentAiProperties properties;

    private final ObjectMapper objectMapper;

    public ConfirmationStore(AgentKvStore kvStore, AgentAiProperties properties, ObjectMapper objectMapper) {
        this.kvStore = kvStore;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public void save(ConfirmationRecord record) {
        try {
            String json = objectMapper.writeValueAsString(record);
            long ttlMinutes = Math.max(1L, properties.getConfirmation().getTtlMinutes());
            kvStore.set(key(record.confirmationId()), json, Duration.ofMinutes(ttlMinutes));
        } catch (JsonProcessingException e) {
            throw new ConfirmationUnavailableException("确认单序列化失败，无法发起写操作确认", e);
        } catch (AgentKvStoreException e) {
            throw new ConfirmationUnavailableException("确认单存储暂不可用，无法发起写操作确认", e);
        }
    }

    /** 读取但不消费，用于属主/过期校验。 */
    public Optional<ConfirmationRecord> find(String confirmationId) {
        try {
            return kvStore.get(key(confirmationId)).map(this::deserialize);
        } catch (AgentKvStoreException e) {
            throw new ConfirmationUnavailableException("确认单存储暂不可用", e);
        }
    }

    /** 原子读取并删除，保证一次性消费。 */
    public Optional<ConfirmationRecord> take(String confirmationId) {
        try {
            return kvStore.take(key(confirmationId)).map(this::deserialize);
        } catch (AgentKvStoreException e) {
            throw new ConfirmationUnavailableException("确认单存储暂不可用", e);
        }
    }

    private String key(String confirmationId) {
        return KEY_PREFIX + confirmationId;
    }

    private ConfirmationRecord deserialize(String json) {
        try {
            return objectMapper.readValue(json, ConfirmationRecord.class);
        } catch (JsonProcessingException e) {
            throw new ConfirmationUnavailableException("确认单读取失败，请重新发起操作", e);
        }
    }
}
