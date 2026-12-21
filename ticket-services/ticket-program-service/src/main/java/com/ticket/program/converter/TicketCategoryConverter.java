package com.ticket.program.converter;

import com.ticket.program.entity.TicketCategory;
import com.ticket.program.entity.po.TicketCategoryPO;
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
