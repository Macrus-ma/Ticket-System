package com.ticket.agent.infrastructure.rag;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 启动后检查 active 知识版本的 ES 索引是否已按当前 mapping 版本重建，避免静默走 ES 降级链路。
 */
@Component
@RequiredArgsConstructor
public class KnowledgeIndexReadinessLogger {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIndexReadinessLogger.class);

    private final KnowledgeVersionManager knowledgeVersionManager;

    private final ElasticsearchKnowledgeStore elasticsearchKnowledgeStore;

    @EventListener(ApplicationReadyEvent.class)
    public void checkActiveIndex() {
        KnowledgeVersionManager.ActiveKnowledge active = knowledgeVersionManager.current();
        if (!elasticsearchKnowledgeStore.isEnabled() || active.classpathFallback() || active.indexName() == null) {
            return;
        }
        try {
            if (!elasticsearchKnowledgeStore.indexExists(active.indexName())) {
                log.warn("active 知识版本 ES 索引不存在，请执行管理端重建索引：versionId={} index={} "
                                + "POST /api/agent/admin/knowledge/versions/{}/reindex?reembed=false",
                        active.versionId(), active.indexName(), active.versionId());
            }
        } catch (RuntimeException e) {
            log.warn("启动检查 active 知识版本 ES 索引失败，检索将按既有降级链路处理 index={}",
                    active.indexName(), e);
        }
    }
}
