package com.ticket.agent.converter;

import com.ticket.agent.entity.KnowledgeVersion;
import com.ticket.agent.entity.po.KnowledgeVersionPO;
import com.ticket.agent.enums.KnowledgeVersionStatus;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface KnowledgeVersionConverter {

    @Mapping(target = "status", expression = "java(version.status().name())")
    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    KnowledgeVersionPO toPO(KnowledgeVersion version);

    @Mapping(target = "status", expression = "java(KnowledgeVersionStatus.valueOf(po.getStatus()))")
    @Mapping(target = "description", defaultValue = "")
    @Mapping(target = "embeddingProvider", defaultValue = "")
    @Mapping(target = "embeddingModel", defaultValue = "")
    @Mapping(target = "embeddingDimensions", defaultValue = "0")
    KnowledgeVersion toDomain(KnowledgeVersionPO po);
}
