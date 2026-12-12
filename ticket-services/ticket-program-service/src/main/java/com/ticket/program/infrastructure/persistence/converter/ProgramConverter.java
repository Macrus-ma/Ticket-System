package com.ticket.program.infrastructure.persistence.converter;

import com.ticket.program.domain.model.Program;
import com.ticket.program.infrastructure.persistence.po.ProgramPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ProgramConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    ProgramPO toPO(Program program);

    Program toDomain(ProgramPO po);
}
