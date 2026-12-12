package com.ticket.basedata.infrastructure.persistence.converter;

import com.ticket.basedata.domain.model.Area;
import com.ticket.basedata.infrastructure.persistence.po.AreaPO;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AreaConverter {

    Area toDomain(AreaPO po);
}
