package com.ticket.trade.converter.order;

import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderItemDTO;
import com.ticket.api.order.dto.OrderTicketDTO;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.trade.dto.order.OrderPage;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderItem;
import com.ticket.trade.entity.order.OrderRequest;
import com.ticket.trade.entity.order.OrderTicketUser;
import com.ticket.trade.vo.order.OrderStatusResponse;
import com.ticket.trade.vo.order.PayInfoResponse;

import java.util.Arrays;
import java.util.List;

/**
 * 领域模型 → 对外 DTO 的转换。
 * 契约 DTO 定义在 ticket-api，改这里之前先确认跨服务兼容性。
 */
public final class OrderAssembler {

    private OrderAssembler() {
    }

    private static String statusDescription(Order order) {
        if (order.getStatus() == OrderStatus.PAID && order.getIssueNextAttemptAt() != null) {
            return "已支付，出票中";
        }
        return order.getStatus() == null ? null : order.getStatus().getDescription();
    }

    public static OrderDTO toDTO(Order order) {
        List<OrderItemDTO> items = order.getItems().stream().map(OrderAssembler::toItemDTO).toList();
        List<OrderTicketDTO> tickets = order.getTickets().stream().map(OrderAssembler::toTicketDTO).toList();
        return new OrderDTO(
                order.getOrderNumber(),
                order.getUserId(),
                order.getProgramId(),
                order.getProgramTitle(),
                order.getVenueName(),
                order.getShowTime(),
                order.getTotalAmount(),
                order.getStatus() == null ? null : order.getStatus().getCode(),
                statusDescription(order),
                order.getPayTime(),
                order.getCancelTime(),
                order.getCreateTime(),
                items,
                tickets,
                order.isPending(),
                order.getFailureCode(),
                order.getFailureReason(),
                order.getShowTimeId(),
                order.getExpireAt(),
                order.getRefundedAmount(),
                order.getRefundedTicketCount());
    }

    public static PageResult<OrderDTO> toPageResult(OrderPage page) {
        List<OrderDTO> records = page.orders().stream().map(OrderAssembler::toDTO).toList();
        return PageResult.of(records, page.total(), page.page(), page.size());
    }

    public static OrderStatusResponse toStatusResponse(Order order) {
        return new OrderStatusResponse(
                order.getOrderNumber(),
                order.getStatus() == null ? null : order.getStatus().getCode(),
                statusDescription(order),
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
        return new OrderTicketDTO(ticket.getTicketUserId(), ticket.getName(), ticket.getIdNumber(),
                ticket.getSeatInfo(), ticket.getSeatNo());
    }

    /** 未完成的下单请求只展示处理状态，失败时附上持久化的业务错误。 */
    public static Order pendingOrder(OrderRequest request) {
        Order order = new Order();
        order.setOrderNumber(request.getOrderNumber());
        order.setUserId(request.getUserId());
        boolean failed = OrderRequest.FAILED.equals(request.getState());
        order.setPending(!failed);
        if (failed) {
            order.setFailureCode(request.getFailureCode());
            ResultCode reason = Arrays.stream(ResultCode.values()).
                    filter(code -> Integer.valueOf(code.getCode()).equals(request.getFailureCode())).
                    findFirst().
                    orElse(ResultCode.BUSINESS_ERROR);
            order.setFailureReason(reason.getMessage());
        }
        return order;
    }
}
