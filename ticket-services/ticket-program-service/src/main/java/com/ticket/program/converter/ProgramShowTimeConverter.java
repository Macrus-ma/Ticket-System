package com.ticket.program.converter;

import com.ticket.program.entity.ProgramShowTime;
import com.ticket.program.entity.po.ProgramShowTimePO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ProgramShowTimeConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    ProgramShowTimePO toPO(ProgramShowTime programShowTime);

    ProgramShowTime toDomain(ProgramShowTimePO po);
}
