package com.ticket.program.infrastructure.persistence.converter;

import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.infrastructure.persistence.po.TicketCategoryPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface TicketCategoryConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "version", defaultValue = "0")
    TicketCategoryPO toPO(TicketCategory ticketCategory);

    TicketCategory toDomain(TicketCategoryPO po);
}
