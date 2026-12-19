package com.ticket.agent.domain.repository;

import com.ticket.agent.domain.model.KnowledgeDocument;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 知识库版本、文档与片段的仓储。写入一律面向不可变版本：草稿只新增，发布只切状态，
 * 向量回填只更新 embedding 列。
 */
public interface KnowledgeRepository {

    List<KnowledgeVersion> listVersions();

    Optional<KnowledgeVersion> findVersion(Long id);

    Optional<KnowledgeVersion> findActiveVersion();

    List<KnowledgeDocument> findDocuments(Long versionId);

    List<StoredKnowledgeChunk> findChunks(Long versionId);

    int nextVersionNo();

    void insertVersion(KnowledgeVersion version);

    void insertDocuments(List<KnowledgeDocument> documents);

    void insertChunks(List<StoredKnowledgeChunk> chunks);

    void updateChunkEmbeddings(List<StoredKnowledgeChunk> chunks);

    void updateVersionEmbedding(KnowledgeVersion version);

    void retireActiveVersions();

    void activateVersion(Long versionId, LocalDateTime publishedAt);
}
