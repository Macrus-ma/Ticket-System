package com.ticket.program.infrastructure.persistence.converter;

import com.ticket.program.domain.model.ProgramCategory;
import com.ticket.program.infrastructure.persistence.po.ProgramCategoryPO;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ProgramCategoryConverter {

    ProgramCategory toDomain(ProgramCategoryPO po);
}
