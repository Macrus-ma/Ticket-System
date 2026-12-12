package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.infrastructure.persistence.po.AiTracePO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AiTraceConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    AiTracePO toPO(AiTrace aiTrace);

    @Mapping(target = "promptTokens", defaultValue = "0")
    @Mapping(target = "completionTokens", defaultValue = "0")
    @Mapping(target = "totalTokens", defaultValue = "0")
    @Mapping(target = "latencyMs", defaultValue = "0")
    @Mapping(target = "estimatedCost", defaultValue = "0")
    @Mapping(target = "success", defaultValue = "0")
    @Mapping(target = "errorMessage", defaultExpression = "java(\"\")")
    AiTrace toDomain(AiTracePO po);
}
