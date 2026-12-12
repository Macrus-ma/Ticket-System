package com.ticket.order.interfaces.assembler;

import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderItemDTO;
import com.ticket.api.order.dto.OrderTicketDTO;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderPage;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.interfaces.dto.OrderStatusResponse;
import com.ticket.order.interfaces.dto.PayInfoResponse;

import java.util.List;

/**
 * 领域模型 → 对外 DTO 的转换。
 * 契约 DTO 定义在 ticket-api，改这里之前先确认跨服务兼容性。
 */
public final class OrderAssembler {

    private OrderAssembler() {
    }

    public static OrderDTO toDTO(Order order) {
        List<OrderItemDTO> items = order.getItems() == null ? List.of() : order.getItems().stream()
                .map(OrderAssembler::toItemDTO)
                .toList();
        List<OrderTicketDTO> tickets = order.getTickets() == null ? List.of() : order.getTickets().stream()
                .map(OrderAssembler::toTicketDTO)
                .toList();
        return new OrderDTO(
                order.getOrderNumber(),
                order.getUserId(),
                order.getProgramId(),
                order.getProgramTitle(),
                order.getVenueName(),
                order.getShowTime(),
                order.getTotalAmount(),
                order.getStatus() == null ? null : order.getStatus().getCode(),
                order.getStatus() == null ? null : order.getStatus().getDescription(),
                order.getPayTime(),
                order.getCancelTime(),
                order.getCreateTime(),
                items,
                tickets,
                order.isPending(),
                order.getFailureCode(),
                order.getFailureReason(),
                order.getShowTimeId(),
                order.getExpireAt());
    }

    public static PageResult<OrderDTO> toPageResult(OrderPage page, int pageNo, int size) {
        List<OrderDTO> records = page.orders().stream().map(OrderAssembler::toDTO).toList();
        return PageResult.of(records, page.total(), pageNo, size);
    }

    public static OrderStatusResponse toStatusResponse(Order order) {
        return new OrderStatusResponse(
                order.getOrderNumber(),
                order.getStatus() == null ? null : order.getStatus().getCode(),
                order.getStatus() == null ? null : order.getStatus().getDescription(),
                order.getPayTime(),
                order.getCancelTime(),
                order.isPending(),
                order.getFailureCode(), order.getFailureReason());
    }

    public static PayInfoResponse toPayInfo(PayBillDTO bill) {
        return new PayInfoResponse(
                bill.outOrderNo(),
                bill.payUrl() == null ? "" : bill.payUrl(),
                bill.channel(),
                bill.amount());
    }

    private static OrderItemDTO toItemDTO(OrderItem item) {
        return new OrderItemDTO(item.getCategoryId(), item.getCategoryName(), item.getPrice(), item.getQuantity());
    }

    private static OrderTicketDTO toTicketDTO(OrderTicketUser ticket) {
        return new OrderTicketDTO(ticket.getTicketUserId(), ticket.getName(), ticket.getIdNumber(), ticket.getSeatInfo());
    }
}
