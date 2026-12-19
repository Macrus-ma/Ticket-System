package com.ticket.order.infrastructure.persistence.converter;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderTicketUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class OrderConverterTest {

    private final OrderConverter orders = Mappers.getMapper(OrderConverter.class);

    @Test
    @DisplayName("订单快照字段完整转换，插入审计字段留给持久化层")
    void preservesOrderSnapshotAndLeavesInsertFieldsToPersistence() {
        Order order = new Order();
        order.setOrderNumber("202612120001");
        order.setShowTimeId(3002L);
        order.setShowTime(LocalDateTime.of(2027, 1, 1, 19, 30));
        order.setExpireAt(LocalDateTime.of(2026, 12, 12, 16, 0));
        order.setStatus(OrderStatus.NO_PAY);
        order.setCreateTime(order.getExpireAt().minusMinutes(15));

        var row = orders.toPO(order, 42L);
        assertThat(row.getId()).isEqualTo(42L);
        assertThat(row.getStatus()).isEqualTo(OrderStatus.NO_PAY.getCode());
        assertThat(row.getVersion()).isZero();
        assertThat(row.getCreateTime()).isNull();
        row.setCreateTime(order.getCreateTime());

        Order restored = orders.toDomain(row);
        assertThat(restored.getShowTimeId()).isEqualTo(order.getShowTimeId());
        assertThat(restored.getShowTime()).isEqualTo(order.getShowTime());
        assertThat(restored.getExpireAt()).isEqualTo(order.getExpireAt());
        assertThat(restored.getCreateTime()).isEqualTo(order.getCreateTime());
        assertThat(restored.getStatus()).isEqualTo(OrderStatus.NO_PAY);

        OrderItem item = new OrderItem(2001L, "看台票", new BigDecimal("100.00"), 1);
        OrderTicketUser ticket = new OrderTicketUser(7L, "购票人", "masked", "A-01", "A1");
        var itemRow = orders.toPO(item, 43L, row.getId(), row.getOrderNumber());
        var ticketRow = orders.toPO(ticket, 44L, row.getId(), row.getOrderNumber());
        assertThat(itemRow.getOrderId()).isEqualTo(row.getId());
        assertThat(ticketRow.getOrderNumber()).isEqualTo(row.getOrderNumber());
        OrderItem restoredItem = orders.toDomain(itemRow);
        assertThat(restoredItem.getCategoryId()).isEqualTo(item.getCategoryId());
        assertThat(restoredItem.getPrice()).isEqualByComparingTo(item.getPrice());
        assertThat(restoredItem.getQuantity()).isEqualTo(item.getQuantity());
        OrderTicketUser restoredTicket = orders.toDomain(ticketRow);
        assertThat(restoredTicket.getTicketUserId()).isEqualTo(ticket.getTicketUserId());
        assertThat(restoredTicket.getIdNumber()).isEqualTo(ticket.getIdNumber());
        assertThat(restoredTicket.getSeatInfo()).isEqualTo(ticket.getSeatInfo());
        assertThat(restoredTicket.getSeatNo()).isEqualTo(ticket.getSeatNo());
    }

}
