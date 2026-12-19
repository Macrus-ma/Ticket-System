package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 把指定知识版本的向量索引写入 ES 与 Redis 快照。
 * <p>
 * 两个外部索引都按 best-effort 处理：MySQL 中的版本片段与向量才是事实源，ES 或 Redis 任一写入失败
 * 都不阻止发布/回滚（运行时按 ES → Redis → 关键词依次降级），但会把失败结果返回给管理端提示重建索引。
 * </p>
 */
@Component
@RequiredArgsConstructor
public class KnowledgeIndexPublisher {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIndexPublisher.class);

    private final ElasticsearchKnowledgeStore elasticsearchStore;

    private final KnowledgeSnapshotStore snapshotStore;

    private final AgentAiProperties properties;

    public IndexOutcome publish(KnowledgeVersion version, List<StoredKnowledgeChunk> chunks, boolean reuseExistingEs) {
        boolean esIndexed = false;
        boolean esReused = false;
        String esError = null;
        if (elasticsearchStore.isEnabled()) {
            try {
                String indexName = version.indexName(properties.getKnowledge().getIndexPrefix());
                if (reuseExistingEs && elasticsearchStore.indexExists(indexName)) {
                    esReused = true;
                } else {
                    elasticsearchStore.replaceIndex(indexName, version.embeddingDimensions(), chunks);
                    esIndexed = true;
                }
            } catch (RuntimeException e) {
                esError = shortMessage(e);
                log.warn("发布知识库 ES 索引失败 versionId={}，运行时将降级 Redis 快照/关键词", version.id(), e);
            }
        }
        boolean redisSnapshot = snapshotStore.save(new KnowledgeSnapshot(version.id(), version.versionNo(),
                version.embeddingProvider(), version.embeddingModel(), version.embeddingDimensions(), chunks));
        return new IndexOutcome(esIndexed, esReused, redisSnapshot,
                elasticsearchStore.isEnabled(), esError);
    }

    private String shortMessage(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    /** 索引发布结果，供管理端接口展示降级警告 */
    public record IndexOutcome(boolean esIndexed, boolean esReused, boolean redisSnapshot,
                               boolean esConfigured, String esError) {

        public List<String> warnings() {
            java.util.List<String> warnings = new java.util.ArrayList<>();
            if (esConfigured && !esIndexed && !esReused) {
                warnings.add("ES 索引写入失败，当前版本将依赖 Redis 快照或关键词降级：" + esError);
            }
            if (!redisSnapshot) {
                warnings.add("Redis 向量快照写入失败；ES 不可用时会降级为关键词检索");
            }
            return warnings;
        }
    }
}
