package com.ticket.agent.infrastructure.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.KnowledgeVersionStatus;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 索引兼容策略单测：索引名带 mapping 版本后缀，旧 analyzer 索引存在时也不会被静默复用。
 */
class KnowledgeIndexPublisherTest {

    @Test
    @DisplayName("旧 analyzer 索引存在时回滚/发布不会复用旧索引，而是按新索引名重建")
    void neverReusesLegacyIndexWithoutCjkSuffix() {
        AgentAiProperties properties = new AgentAiProperties();
        FakeElasticsearchStore store = new FakeElasticsearchStore();
        store.existing.add("ticket-knowledge-v5");
        KnowledgeIndexPublisher publisher = new KnowledgeIndexPublisher(store,
                new KnowledgeSnapshotStore(new InMemoryAgentKvStore(), properties, new ObjectMapper()), properties);
        KnowledgeVersion version = new KnowledgeVersion(5L, 5, KnowledgeVersionStatus.RETIRED, "测试",
                1, "local", "test-model", 2, 1L, LocalDateTime.now(), LocalDateTime.now());
        List<StoredKnowledgeChunk> chunks = List.of(new StoredKnowledgeChunk(1L, 5L, 10L, 0,
                "退票时间与手续费", "开演前 7 天以上不收取手续费", "退票", "refund-rules.md", "hash-1",
                List.of(1f, 0f)));

        KnowledgeIndexPublisher.IndexOutcome outcome = publisher.publish(version, chunks, true);

        assertThat(outcome.esReused()).isFalse();
        assertThat(outcome.esIndexed()).isTrue();
        assertThat(store.checkedIndexes).containsExactly("ticket-knowledge-v5-cjk");
        assertThat(store.replacedIndexes).containsExactly("ticket-knowledge-v5-cjk");
    }

    @Test
    @DisplayName("已存在带 cjk 后缀的新索引时回滚可复用")
    void reusesIndexWithCurrentMappingVersion() {
        AgentAiProperties properties = new AgentAiProperties();
        FakeElasticsearchStore store = new FakeElasticsearchStore();
        store.existing.add("ticket-knowledge-v5-cjk");
        KnowledgeIndexPublisher publisher = new KnowledgeIndexPublisher(store,
                new KnowledgeSnapshotStore(new InMemoryAgentKvStore(), properties, new ObjectMapper()), properties);
        KnowledgeVersion version = new KnowledgeVersion(5L, 5, KnowledgeVersionStatus.RETIRED, "测试",
                1, "local", "test-model", 2, 1L, LocalDateTime.now(), LocalDateTime.now());

        KnowledgeIndexPublisher.IndexOutcome outcome = publisher.publish(version, List.of(), true);

        assertThat(outcome.esReused()).isTrue();
        assertThat(outcome.esIndexed()).isFalse();
        assertThat(store.replacedIndexes).isEmpty();
    }

    private static final class FakeElasticsearchStore extends ElasticsearchKnowledgeStore {

        private final List<String> existing = new ArrayList<>();

        private final List<String> checkedIndexes = new ArrayList<>();

        private final List<String> replacedIndexes = new ArrayList<>();

        private FakeElasticsearchStore() {
            super(new AgentAiProperties());
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public boolean indexExists(String index) {
            checkedIndexes.add(index);
            return existing.contains(index);
        }

        @Override
        public void replaceIndex(String index, int dimensions, List<StoredKnowledgeChunk> chunks) {
            replacedIndexes.add(index);
        }
    }
}
