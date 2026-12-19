package com.ticket.agent.application;

import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.domain.repository.KnowledgeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 知识库版本状态与向量回填的事务边界。所有状态切换都只在这里做，
 * 保证「旧 active 置 RETIRED + 目标版本置 ACTIVE」在同一事务提交，读取方不会看到无 active 的中间态。
 */
@Service
@RequiredArgsConstructor
public class KnowledgeActivationService {

    private final KnowledgeRepository knowledgeRepository;

    /** 发布或回滚：回填向量/元数据，并在同一事务内原子切换 active 版本 */
    @Transactional(rollbackFor = Exception.class)
    public void activate(KnowledgeVersion version, java.util.List<StoredKnowledgeChunk> chunksToPersist) {
        if (chunksToPersist != null && !chunksToPersist.isEmpty()) {
            knowledgeRepository.updateChunkEmbeddings(chunksToPersist);
        }
        knowledgeRepository.updateVersionEmbedding(version);
        knowledgeRepository.retireActiveVersions();
        knowledgeRepository.activateVersion(version.id(), LocalDateTime.now());
    }

    /** 仅重建索引或重新向量化，不改变 active 状态 */
    @Transactional(rollbackFor = Exception.class)
    public void updateIndexData(KnowledgeVersion version, java.util.List<StoredKnowledgeChunk> chunksToPersist) {
        if (chunksToPersist != null && !chunksToPersist.isEmpty()) {
            knowledgeRepository.updateChunkEmbeddings(chunksToPersist);
        }
        knowledgeRepository.updateVersionEmbedding(version);
    }
}
