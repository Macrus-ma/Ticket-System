package com.ticket.order.infrastructure.persistence.converter;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderOutboxEvent;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.model.OutboxStatus;
import com.ticket.order.infrastructure.persistence.po.OrderOutboxEventPO;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class OrderConverterTest {

    private final OrderConverter orders = Mappers.getMapper(OrderConverter.class);
    private final OrderOutboxEventConverter events = Mappers.getMapper(OrderOutboxEventConverter.class);

    @Test
    void preservesOrderSnapshotAndLeavesInsertFieldsToPersistence() {
        Order order = new Order();
        order.setOrderNumber("202612120001");
        order.setShowTimeId(3002L);
        order.setShowTime(LocalDateTime.of(2027, 1, 1, 19, 30));
        order.setExpireAt(LocalDateTime.of(2026, 12, 12, 16, 0));
        order.setStatus(OrderStatus.NO_PAY);
        order.setCreateTime(order.getExpireAt().minusMinutes(15));

        var row = orders.toPO(order, 42L);
        assertEquals(42L, row.getId());
        assertEquals(OrderStatus.NO_PAY.getCode(), row.getStatus());
        assertEquals(0, row.getVersion());
        assertNull(row.getCreateTime());
        row.setCreateTime(order.getCreateTime());

        Order restored = orders.toDomain(row);
        assertEquals(order.getShowTimeId(), restored.getShowTimeId());
        assertEquals(order.getShowTime(), restored.getShowTime());
        assertEquals(order.getExpireAt(), restored.getExpireAt());
        assertEquals(order.getCreateTime(), restored.getCreateTime());
        assertEquals(OrderStatus.NO_PAY, restored.getStatus());

        OrderItem item = new OrderItem(2001L, "看台票", new BigDecimal("100.00"), 1);
        OrderTicketUser ticket = new OrderTicketUser(7L, "购票人", "masked", "A-01", "A1");
        var itemRow = orders.toPO(item, 43L, row.getId(), row.getOrderNumber());
        var ticketRow = orders.toPO(ticket, 44L, row.getId(), row.getOrderNumber());
        assertEquals(row.getId(), itemRow.getOrderId());
        assertEquals(row.getOrderNumber(), ticketRow.getOrderNumber());
        OrderItem restoredItem = orders.toDomain(itemRow);
        assertEquals(item.getCategoryId(), restoredItem.getCategoryId());
        assertEquals(item.getPrice(), restoredItem.getPrice());
        assertEquals(item.getQuantity(), restoredItem.getQuantity());
        OrderTicketUser restoredTicket = orders.toDomain(ticketRow);
        assertEquals(ticket.getTicketUserId(), restoredTicket.getTicketUserId());
        assertEquals(ticket.getIdNumber(), restoredTicket.getIdNumber());
        assertEquals(ticket.getSeatInfo(), restoredTicket.getSeatInfo());
        assertEquals(ticket.getSeatNo(), restoredTicket.getSeatNo());
    }

    @Test
    void restoresLegacyOutboxDefaults() {
        OrderOutboxEventPO row = new OrderOutboxEventPO();
        row.setOrderNumber("202612120001");
        row.setEventId("create-order");

        OrderOutboxEvent event = events.toDomain(row);

        assertEquals(OutboxStatus.PENDING, event.status());
        assertEquals(0, event.retryCount());
        assertEquals(row.getEventId(), event.eventId());
    }
}
