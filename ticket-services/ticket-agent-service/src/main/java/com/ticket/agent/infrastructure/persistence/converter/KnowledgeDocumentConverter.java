package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.KnowledgeDocument;
import com.ticket.agent.infrastructure.persistence.po.KnowledgeDocumentPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface KnowledgeDocumentConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    KnowledgeDocumentPO toPO(KnowledgeDocument document);

    KnowledgeDocument toDomain(KnowledgeDocumentPO po);
}
