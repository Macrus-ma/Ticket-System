package com.ticket.order.application.event;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderTicketUser;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 下单事件（异步落单）。
 * <p>
 * 事件携带「落库 + 失败补偿」所需的全部信息：消费者不需要再回调节目/用户服务，
 * 避免异步链路里出现二次 RPC 和额外的失败点。
 * </p>
 */
public record OrderCreateEvent(
        String eventId,
        String orderNumber,
        String clientToken,
        Long userId,
        Long programId,
        String programTitle,
        String venueName,
        LocalDateTime showTime,
        BigDecimal totalAmount,
        Integer status,
        LocalDateTime createdAt,
        List<Item> items,
        List<Ticket> tickets,
        Long categoryId,
        Integer quantity,
        Long showTimeId,
        String traceparent
) {

    public record Item(Long categoryId, String categoryName, BigDecimal price, Integer quantity) {
    }

    public record Ticket(Long ticketUserId, String name, String idNumber, String seatInfo, String seatNo) {
    }

    public static OrderCreateEvent from(Order order, OrderCreateCommand command, String traceparent) {
        List<Item> items = order.getItems().stream().
                map(OrderCreateEvent::toItem).
                toList();
        List<Ticket> tickets = order.getTickets().stream().
                map(OrderCreateEvent::toTicket).
                toList();
        OrderItem first = order.getItems().isEmpty() ? null : order.getItems().get(0);
        return new OrderCreateEvent(
                java.util.UUID.randomUUID().toString(),
                order.getOrderNumber(),
                order.getClientToken(),
                order.getUserId(),
                order.getProgramId(),
                order.getProgramTitle(),
                order.getVenueName(),
                order.getShowTime(),
                order.getTotalAmount(),
                order.getStatus() == null ? null : order.getStatus().getCode(),
                order.getCreateTime() == null ? LocalDateTime.now() : order.getCreateTime(),
                items,
                tickets,
                first == null ? command.categoryId() : first.getCategoryId(),
                command.quantity(), order.getShowTimeId(), traceparent);
    }

    public Order toOrder() {
        Order order = new Order();
        order.setOrderNumber(orderNumber);
        order.setClientToken(clientToken);
        order.setUserId(userId);
        order.setProgramId(programId);
        order.setProgramTitle(programTitle == null ? "" : programTitle);
        order.setVenueName(venueName == null ? "" : venueName);
        order.setShowTimeId(showTimeId);
        order.setShowTime(showTime);
        order.setTotalAmount(totalAmount);
        order.setStatus(OrderStatus.NO_PAY);
        if (items != null) {
            order.setItems(items.stream().map(item ->
                    new OrderItem(item.categoryId(), item.categoryName(), item.price(), item.quantity())).toList());
        }
        if (tickets != null) {
            order.setTickets(tickets.stream().map(ticket ->
                    new OrderTicketUser(ticket.ticketUserId(), ticket.name(), ticket.idNumber(), ticket.seatInfo(),
                            ticket.seatNo())).toList());
        }
        return order;
    }

    private static Item toItem(OrderItem item) {
        return new Item(item.getCategoryId(), item.getCategoryName(), item.getPrice(), item.getQuantity());
    }

    private static Ticket toTicket(OrderTicketUser ticket) {
        return new Ticket(ticket.getTicketUserId(), ticket.getName(), ticket.getIdNumber(), ticket.getSeatInfo(),
                ticket.getSeatNo());
    }
}
