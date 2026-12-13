package com.ticket.order.infrastructure.persistence.converter;

import com.ticket.order.domain.model.OrderOutboxEvent;
import com.ticket.order.domain.model.OutboxStatus;
import com.ticket.order.infrastructure.persistence.po.OrderOutboxEventPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface OrderOutboxEventConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "status", expression = "java(orderOutboxEvent.status().getCode())")
    @Mapping(target = "claimToken", ignore = true)
    OrderOutboxEventPO toPO(OrderOutboxEvent orderOutboxEvent);

    @Mapping(target = "status", expression = "java(toStatus(po.getStatus()))")
    @Mapping(target = "retryCount", defaultValue = "0")
    OrderOutboxEvent toDomain(OrderOutboxEventPO po);

    default OutboxStatus toStatus(Integer code) {
        return code == null ? OutboxStatus.PENDING : OutboxStatus.of(code);
    }
}
