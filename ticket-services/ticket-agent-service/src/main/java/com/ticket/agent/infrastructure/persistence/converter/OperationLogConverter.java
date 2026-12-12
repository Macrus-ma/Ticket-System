package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.infrastructure.persistence.po.OperationLogPO;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.ERROR, imports = SnowflakeIdGenerator.class)
public interface OperationLogConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "id", expression = "java(operationLog.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : operationLog.id())")
    @Mapping(target = "traceId", defaultExpression = "java(\"\")")
    OperationLogPO toPO(OperationLog operationLog);

    OperationLog toDomain(OperationLogPO po);
}
