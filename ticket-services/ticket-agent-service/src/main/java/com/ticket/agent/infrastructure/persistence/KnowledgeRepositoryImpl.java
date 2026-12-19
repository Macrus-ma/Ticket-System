package com.ticket.agent.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ticket.agent.domain.model.KnowledgeDocument;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.KnowledgeVersionStatus;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.domain.repository.KnowledgeRepository;
import com.ticket.agent.infrastructure.persistence.converter.KnowledgeChunkConverter;
import com.ticket.agent.infrastructure.persistence.converter.KnowledgeDocumentConverter;
import com.ticket.agent.infrastructure.persistence.converter.KnowledgeVersionConverter;
import com.ticket.agent.infrastructure.persistence.mapper.KnowledgeChunkMapper;
import com.ticket.agent.infrastructure.persistence.mapper.KnowledgeDocumentMapper;
import com.ticket.agent.infrastructure.persistence.mapper.KnowledgeVersionMapper;
import com.ticket.agent.infrastructure.persistence.po.KnowledgeChunkPO;
import com.ticket.agent.infrastructure.persistence.po.KnowledgeDocumentPO;
import com.ticket.agent.infrastructure.persistence.po.KnowledgeVersionPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 知识库仓储实现。草稿创建后内容不可变，所有更新都只针对状态/向量回填，降低回滚时的数据漂移风险。
 */
@Repository
@RequiredArgsConstructor
public class KnowledgeRepositoryImpl implements KnowledgeRepository {

    private final KnowledgeVersionMapper versionMapper;

    private final KnowledgeDocumentMapper documentMapper;

    private final KnowledgeChunkMapper chunkMapper;

    private final KnowledgeVersionConverter versionConverter;

    private final KnowledgeDocumentConverter documentConverter;

    private final KnowledgeChunkConverter chunkConverter;

    @Override
    public List<KnowledgeVersion> listVersions() {
        return versionMapper.selectList(new LambdaQueryWrapper<KnowledgeVersionPO>().
                        orderByDesc(KnowledgeVersionPO::getVersionNo)).
                stream().map(versionConverter::toDomain).toList();
    }

    @Override
    public Optional<KnowledgeVersion> findVersion(Long id) {
        return Optional.ofNullable(versionMapper.selectById(id)).map(versionConverter::toDomain);
    }

    @Override
    public Optional<KnowledgeVersion> findActiveVersion() {
        KnowledgeVersionPO active = versionMapper.selectOne(new LambdaQueryWrapper<KnowledgeVersionPO>().
                eq(KnowledgeVersionPO::getStatus, KnowledgeVersionStatus.ACTIVE.name()).
                orderByDesc(KnowledgeVersionPO::getVersionNo).
                last("LIMIT 1"));
        return Optional.ofNullable(active).map(versionConverter::toDomain);
    }

    @Override
    public List<KnowledgeDocument> findDocuments(Long versionId) {
        return documentMapper.selectList(new LambdaQueryWrapper<KnowledgeDocumentPO>().
                        eq(KnowledgeDocumentPO::getVersionId, versionId).
                        orderByAsc(KnowledgeDocumentPO::getId)).
                stream().map(documentConverter::toDomain).toList();
    }

    @Override
    public List<StoredKnowledgeChunk> findChunks(Long versionId) {
        return chunkMapper.selectList(new LambdaQueryWrapper<KnowledgeChunkPO>().
                        eq(KnowledgeChunkPO::getVersionId, versionId).
                        orderByAsc(KnowledgeChunkPO::getChunkIndex, KnowledgeChunkPO::getId)).
                stream().map(chunkConverter::toDomain).toList();
    }

    @Override
    public int nextVersionNo() {
        return versionMapper.nextVersionNo();
    }

    @Override
    public void insertVersion(KnowledgeVersion version) {
        versionMapper.insert(versionConverter.toPO(version));
    }

    @Override
    public void insertDocuments(List<KnowledgeDocument> documents) {
        for (KnowledgeDocument document : documents) {
            documentMapper.insert(documentConverter.toPO(document));
        }
    }

    @Override
    public void insertChunks(List<StoredKnowledgeChunk> chunks) {
        for (StoredKnowledgeChunk chunk : chunks) {
            chunkMapper.insert(chunkConverter.toPO(chunk));
        }
    }

    @Override
    public void updateChunkEmbeddings(List<StoredKnowledgeChunk> chunks) {
        for (StoredKnowledgeChunk chunk : chunks) {
            KnowledgeChunkPO update = new KnowledgeChunkPO();
            update.setId(chunk.id());
            update.setEmbedding(chunkConverter.encodeEmbedding(chunk.embedding()));
            chunkMapper.updateById(update);
        }
    }

    @Override
    public void updateVersionEmbedding(KnowledgeVersion version) {
        versionMapper.update(null, new LambdaUpdateWrapper<KnowledgeVersionPO>().
                eq(KnowledgeVersionPO::getId, version.id()).
                set(KnowledgeVersionPO::getChunkCount, version.chunkCount()).
                set(KnowledgeVersionPO::getEmbeddingProvider, version.embeddingProvider()).
                set(KnowledgeVersionPO::getEmbeddingModel, version.embeddingModel()).
                set(KnowledgeVersionPO::getEmbeddingDimensions, version.embeddingDimensions()));
    }

    @Override
    public void retireActiveVersions() {
        versionMapper.update(null, new LambdaUpdateWrapper<KnowledgeVersionPO>().
                eq(KnowledgeVersionPO::getStatus, KnowledgeVersionStatus.ACTIVE.name()).
                set(KnowledgeVersionPO::getStatus, KnowledgeVersionStatus.RETIRED.name()));
    }

    @Override
    public void activateVersion(Long versionId, LocalDateTime publishedAt) {
        versionMapper.update(null, new LambdaUpdateWrapper<KnowledgeVersionPO>().
                eq(KnowledgeVersionPO::getId, versionId).
                set(KnowledgeVersionPO::getStatus, KnowledgeVersionStatus.ACTIVE.name()).
                set(KnowledgeVersionPO::getPublishedAt, publishedAt));
    }
}
