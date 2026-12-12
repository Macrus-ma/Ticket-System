package com.ticket.program.infrastructure.persistence.converter;

import com.ticket.program.domain.model.ProgramGroup;
import com.ticket.program.infrastructure.persistence.po.ProgramGroupPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ProgramGroupConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    ProgramGroupPO toPO(ProgramGroup programGroup);

    ProgramGroup toDomain(ProgramGroupPO po);
}
