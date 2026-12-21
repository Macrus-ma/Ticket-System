package com.ticket.program.converter;

import com.ticket.program.entity.ProgramGroup;
import com.ticket.program.entity.po.ProgramGroupPO;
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
