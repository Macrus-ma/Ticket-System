package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.model.KnowledgeDocument;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.KnowledgeVersionStatus;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.domain.repository.KnowledgeRepository;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeVersionManagerTest {

    @Test
    @DisplayName("没有已发布版本时退回 classpath 默认知识库")
    void fallsBackToClasspathWhenNoActiveVersion() {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        FakeRepository repository = new FakeRepository();
        AgentAiProperties properties = new AgentAiProperties();

        KnowledgeVersionManager manager = new KnowledgeVersionManager(repository, knowledgeBase, properties);
        manager.initialize();

        KnowledgeVersionManager.ActiveKnowledge state = manager.current();
        assertThat(state.classpathFallback()).isTrue();
        assertThat(state.versionId()).isZero();
        assertThat(state.chunks()).isNotEmpty();
    }

    @Test
    @DisplayName("active 版本变化后刷新内存片段并切换到新版本索引")
    void refreshesWhenActiveVersionChanges() {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        AgentAiProperties properties = new AgentAiProperties();
        properties.getKnowledge().setVersionPollIntervalMs(100L);
        FakeRepository repository = new FakeRepository();
        repository.active = version(1L, 1, "model-a", 2);
        repository.chunks = Map.of(1L, List.of(chunk(1L, 1L, "版本一规则", "版本一内容")));
        KnowledgeVersionManager manager = new KnowledgeVersionManager(repository, knowledgeBase, properties);
        manager.initialize();

        assertThat(manager.current().versionId()).isEqualTo(1L);
        assertThat(knowledgeBase.allChunks()).extracting(KnowledgeChunk::title).containsExactly("版本一规则");

        repository.active = version(2L, 2, "model-b", 4);
        repository.chunks = Map.of(2L, List.of(chunk(2L, 2L, "版本二规则", "版本二内容")));
        // 不调用 forceRefresh，等待超过轮询周期后由 current() 自动回源发现新版本（模拟其他实例）
        sleep(250L);

        assertThat(manager.current().versionId()).isEqualTo(2L);
        assertThat(manager.current().indexName()).isEqualTo("ticket-knowledge-v2-cjk");
        assertThat(knowledgeBase.allChunks()).extracting(KnowledgeChunk::title).containsExactly("版本二规则");

        // DB 抖动时保留上一次有效版本，不让线上检索整体失效
        repository.failure = new IllegalStateException("db down");
        sleep(250L);
        manager.current();
        assertThat(manager.current().versionId()).isEqualTo(2L);
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("测试等待被中断", e);
        }
    }

    private KnowledgeVersion version(Long id, int no, String model, int dimensions) {
        return new KnowledgeVersion(id, no, KnowledgeVersionStatus.ACTIVE, "测试", 1, "openai", model, dimensions,
                1L, LocalDateTime.now(), LocalDateTime.now());
    }

    private StoredKnowledgeChunk chunk(Long id, Long versionId, String title, String content) {
        return new StoredKnowledgeChunk(id, versionId, id, 0, title, content, "规则", "rules.md", "hash",
                List.of(1f, 0f));
    }

    /** 只实现读取所需的假仓储，避免单测连数据库 */
    private static final class FakeRepository implements KnowledgeRepository {

        private KnowledgeVersion active;

        private Map<Long, List<StoredKnowledgeChunk>> chunks = Map.of();

        private RuntimeException failure;

        @Override
        public List<KnowledgeVersion> listVersions() {
            return active == null ? List.of() : List.of(active);
        }

        @Override
        public Optional<KnowledgeVersion> findVersion(Long id) {
            return Optional.ofNullable(active);
        }

        @Override
        public Optional<KnowledgeVersion> findActiveVersion() {
            if (failure != null) {
                throw failure;
            }
            return Optional.ofNullable(active);
        }

        @Override
        public List<KnowledgeDocument> findDocuments(Long versionId) {
            return new ArrayList<>();
        }

        @Override
        public List<StoredKnowledgeChunk> findChunks(Long versionId) {
            if (failure != null) {
                throw failure;
            }
            return chunks.getOrDefault(versionId, List.of());
        }

        @Override
        public int nextVersionNo() {
            return 1;
        }

        @Override
        public void insertVersion(KnowledgeVersion version) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insertDocuments(List<KnowledgeDocument> documents) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insertChunks(List<StoredKnowledgeChunk> chunks) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updateChunkEmbeddings(List<StoredKnowledgeChunk> chunks) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updateVersionEmbedding(KnowledgeVersion version) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void retireActiveVersions() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void activateVersion(Long versionId, LocalDateTime publishedAt) {
            throw new UnsupportedOperationException();
        }
    }
}
