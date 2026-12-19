package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.domain.repository.KnowledgeRepository;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * 当前生效知识版本的读取与多实例最终一致。
 * <p>
 * 方案：每次检索最多每隔 {@code version-poll-interval-ms} 回源一次 MySQL 的 ACTIVE 版本指针；
 * 发现版本变化就加载该版本片段并替换 {@link KnowledgeBase} 内存索引，同时让向量检索切换到新版本的 ES 索引/快照。
 * 发布/回滚事务提交后，各实例最迟在一个轮询周期内自动生效，无需重启，也不依赖 Redis pub-sub；
 * 单次 DB 抖动保留上一次有效版本，避免检索在故障期间整体失效。
 * </p>
 */
@Component
@RequiredArgsConstructor
public class KnowledgeVersionManager {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeVersionManager.class);

    private final KnowledgeRepository knowledgeRepository;

    private final KnowledgeBase knowledgeBase;

    private final AgentAiProperties properties;

    private volatile ActiveKnowledge current;

    private volatile long lastCheckedAt;

    @PostConstruct
    public void initialize() {
        refresh(true);
    }

    /** 检索入口调用：在轮询窗口内直接返回缓存状态 */
    public ActiveKnowledge current() {
        long pollInterval = Math.max(100L, properties.getKnowledge().getVersionPollIntervalMs());
        if (current == null || System.currentTimeMillis() - lastCheckedAt >= pollInterval) {
            refresh(false);
        }
        ActiveKnowledge state = current;
        if (state != null) {
            return state;
        }
        return fallback();
    }

    /** 管理端发布/回滚/重建索引后立即刷新本实例，其他实例靠轮询 */
    public void forceRefresh() {
        refresh(true);
    }

    private synchronized void refresh(boolean force) {
        long now = System.currentTimeMillis();
        long pollInterval = Math.max(100L, properties.getKnowledge().getVersionPollIntervalMs());
        if (!force && current != null && now - lastCheckedAt < pollInterval) {
            return;
        }
        lastCheckedAt = now;
        try {
            Optional<KnowledgeVersion> active = knowledgeRepository.findActiveVersion();
            if (active.isEmpty()) {
                switchToClasspath();
                return;
            }
            KnowledgeVersion version = active.get();
            ActiveKnowledge state = current;
            if (state != null && state.versionId().equals(version.id())
                    && state.dimensions() == version.embeddingDimensions()
                    && state.embeddingProvider().equals(version.embeddingProvider())
                    && state.embeddingModel().equals(version.embeddingModel())) {
                return;
            }
            List<StoredKnowledgeChunk> storedChunks = knowledgeRepository.findChunks(version.id());
            List<com.ticket.agent.domain.model.KnowledgeChunk> chunks = storedChunks.stream().
                    map(StoredKnowledgeChunk::toKnowledgeChunk).toList();
            knowledgeBase.replaceChunks(chunks);
            current = new ActiveKnowledge(version.id(), version.versionNo(), version.embeddingProvider(),
                    version.embeddingModel(), version.embeddingDimensions(),
                    version.indexName(properties.getKnowledge().getIndexPrefix()), chunks, false);
            log.info("知识库 active 版本切换 versionId={} versionNo={} chunks={} embedding={}/{} dims={}",
                    version.id(), version.versionNo(), chunks.size(), version.embeddingProvider(),
                    version.embeddingModel(), version.embeddingDimensions());
        } catch (RuntimeException e) {
            // DB 短暂不可用时保留上一次有效版本；若启动即失败则退回 classpath 默认知识库，保证规则助手可用
            log.warn("读取知识库 active 版本失败，保留当前版本", e);
            if (current == null) {
                current = fallback();
            }
        }
    }

    private void switchToClasspath() {
        ActiveKnowledge state = current;
        if (state != null && state.classpathFallback()) {
            return;
        }
        knowledgeBase.replaceChunks(knowledgeBase.loadClasspathChunks());
        current = fallback();
        log.info("当前没有已发布的知识库版本，使用 classpath 默认知识库，片段数 {}", current.chunks().size());
    }

    private ActiveKnowledge fallback() {
        return new ActiveKnowledge(0L, 0, "", "", 0, null, knowledgeBase.allChunks(), true);
    }

    /**
     * 当前生效版本快照。
     *
     * @param versionId      0 表示尚未发布任何版本、使用 classpath 默认知识库
     * @param indexName      该版本在 ES 中的索引名；classpath 回退为 null
     * @param classpathFallback 是否为 classpath 默认知识库
     */
    public record ActiveKnowledge(
            Long versionId,
            int versionNo,
            String embeddingProvider,
            String embeddingModel,
            int dimensions,
            String indexName,
            List<com.ticket.agent.domain.model.KnowledgeChunk> chunks,
            boolean classpathFallback
    ) {

        public ActiveKnowledge {
            embeddingProvider = embeddingProvider == null ? "" : embeddingProvider;
            embeddingModel = embeddingModel == null ? "" : embeddingModel;
            chunks = chunks == null ? List.of() : List.copyOf(chunks);
        }
    }
}
