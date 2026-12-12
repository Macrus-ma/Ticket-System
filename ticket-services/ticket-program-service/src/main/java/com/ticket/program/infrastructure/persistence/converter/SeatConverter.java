package com.ticket.program.infrastructure.persistence.converter;

import com.ticket.program.domain.model.Seat;
import com.ticket.program.infrastructure.persistence.po.SeatPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface SeatConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "orderNumber", ignore = true)
    @Mapping(target = "sellStatus", expression = "java(Seat.UNSOLD)")
    @Mapping(target = "version", constant = "0")
    SeatPO toPO(Seat seat);

    @Mapping(target = "status", expression = "java(po.getSellStatus() == null ? Seat.UNSOLD : po.getSellStatus())")
    Seat toDomain(SeatPO po);
}
