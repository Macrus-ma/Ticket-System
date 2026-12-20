package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.AiFeedback;
import com.ticket.agent.infrastructure.persistence.po.AiFeedbackPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AiFeedbackConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    AiFeedbackPO toPO(AiFeedback feedback);

    @Mapping(target = "traceId", defaultExpression = "java(\"\")")
    @Mapping(target = "chatId", defaultExpression = "java(\"\")")
    @Mapping(target = "rating", defaultValue = "0")
    @Mapping(target = "knowledgeVersion", defaultExpression = "java(\"\")")
    @Mapping(target = "toolTrace", defaultExpression = "java(\"\")")
    @Mapping(target = "comment", defaultExpression = "java(\"\")")
    AiFeedback toDomain(AiFeedbackPO po);
}
