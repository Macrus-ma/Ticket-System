package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.persistence.po.KnowledgeChunkPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import java.util.List;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface KnowledgeChunkConverter {

    @Mapping(target = "embedding", source = "embedding")
    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    KnowledgeChunkPO toPO(StoredKnowledgeChunk chunk);

    @Mapping(target = "embedding", source = "embedding")
    @Mapping(target = "withEmbedding", ignore = true)
    StoredKnowledgeChunk toDomain(KnowledgeChunkPO po);

    default String encodeEmbedding(List<Float> embedding) {
        return EmbeddingTextCodec.encode(embedding);
    }

    default List<Float> decodeEmbedding(String embedding) {
        return EmbeddingTextCodec.decode(embedding);
    }
}
