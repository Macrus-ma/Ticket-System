package com.ticket.order.infrastructure.persistence.converter;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.infrastructure.persistence.po.OrderItemPO;
import com.ticket.order.infrastructure.persistence.po.OrderPO;
import com.ticket.order.infrastructure.persistence.po.OrderTicketUserPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.ERROR, imports = OrderStatus.class)
public interface OrderConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "id", source = "id")
    @Mapping(target = "status", expression = "java(order.getStatus().getCode())")
    @Mapping(target = "payTime", ignore = true)
    @Mapping(target = "cancelTime", ignore = true)
    @Mapping(target = "version", constant = "0")
    OrderPO toPO(Order order, long id);

    @Mapping(target = "status", expression = "java(OrderStatus.of(po.getStatus()))")
    @Mapping(target = "items", ignore = true)
    @Mapping(target = "tickets", ignore = true)
    @Mapping(target = "pending", ignore = true)
    @Mapping(target = "failureCode", ignore = true)
    @Mapping(target = "failureReason", ignore = true)
    Order toDomain(OrderPO po);

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "id", source = "id")
    @Mapping(target = "orderId", source = "orderId")
    @Mapping(target = "orderNumber", source = "orderNumber")
    OrderItemPO toPO(OrderItem item, long id, long orderId, String orderNumber);

    OrderItem toDomain(OrderItemPO po);

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "id", source = "id")
    @Mapping(target = "orderId", source = "orderId")
    @Mapping(target = "orderNumber", source = "orderNumber")
    OrderTicketUserPO toPO(OrderTicketUser ticket, long id, long orderId, String orderNumber);

    OrderTicketUser toDomain(OrderTicketUserPO po);
}
