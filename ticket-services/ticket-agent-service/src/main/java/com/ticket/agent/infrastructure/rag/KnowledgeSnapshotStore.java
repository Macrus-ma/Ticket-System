package com.ticket.agent.infrastructure.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 当前版本向量快照的 Redis 存取。读写失败都只记日志并返回空/失败，
 * 调用方据此降级到内存/关键词，不能让缓存故障影响发布与检索主流程。
 */
@Component
@RequiredArgsConstructor
public class KnowledgeSnapshotStore {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeSnapshotStore.class);

    private final AgentKvStore agentKvStore;

    private final AgentAiProperties properties;

    private final ObjectMapper objectMapper;

    public boolean save(KnowledgeSnapshot snapshot) {
        try {
            String key = key(snapshot.versionId());
            String json = objectMapper.writeValueAsString(snapshot);
            agentKvStore.set(key, json, Duration.ofDays(Math.max(1L, properties.getKnowledge().getSnapshotTtlDays())));
            return true;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("写入知识库向量快照失败 versionId={}，ES/Redis 降级能力下降", snapshot.versionId(), e);
            return false;
        }
    }

    public Optional<KnowledgeSnapshot> find(long versionId) {
        try {
            String key = key(versionId);
            Optional<String> value = agentKvStore.get(key);
            if (value.isEmpty() || value.get().isBlank()) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(value.get(), KnowledgeSnapshot.class));
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("读取知识库向量快照失败 versionId={}，将退化为关键词检索", versionId, e);
            return Optional.empty();
        }
    }

    private String key(long versionId) {
        return properties.getKnowledge().getSnapshotKeyPrefix() + ":" + versionId;
    }
}
