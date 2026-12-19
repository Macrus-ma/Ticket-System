package com.ticket.api.order.client;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 订单服务内部接口：支付服务回写状态、AI 助手查询/创建订单。
 */
@FeignClient(name = "ticket-trade-service", contextId = "orderClient")
public interface OrderClient {

    /** 按订单号查询订单详情 */
    @GetMapping("/internal/orders/{orderNumber}")
    Result<OrderDTO> getOrder(@PathVariable("orderNumber") String orderNumber);

    /** 创建订单（内部入口，供 AI 助手代客下单） */
    @PostMapping("/internal/orders")
    Result<OrderDTO> createOrder(@RequestBody OrderCreateCommand command);

    /** 支付成功回写订单状态 */
    @PostMapping("/internal/orders/{orderNumber}/paid")
    Result<Void> markPaid(
            @PathVariable("orderNumber") String orderNumber,
            @RequestBody OrderPaidCommand command);

    /** 退款完成回写订单状态 */
    @PostMapping("/internal/orders/{orderNumber}/refunded")
    Result<Void> markRefunded(@PathVariable("orderNumber") String orderNumber);

    /** 查询指定用户最近一笔订单 */
    @GetMapping("/internal/orders/users/{userId}/latest")
    Result<OrderDTO> getLatestOrder(@PathVariable("userId") Long userId);

    /**
     * 按支付时间游标查询已支付订单（票务补票与出票超时检查专用）。
     * 时间使用 ISO 字符串传输，避免 Feign 对 LocalDateTime 查询参数的格式化差异。
     */
    @GetMapping("/internal/orders/paid")
    Result<List<OrderDTO>> listPaidOrders(@RequestParam("fromPayTime") String fromPayTime,
                                          @RequestParam(value = "afterPayTime", required = false) String afterPayTime,
                                          @RequestParam(value = "afterOrderNumber", required = false)
                                          String afterOrderNumber,
                                          @RequestParam("limit") int limit);

    /** 票务按票退款成功后写订单退款台账并累计退款金额/张数与订单状态（按 ticketRefundNo 幂等） */
    @PostMapping("/internal/orders/refunds")
    Result<OrderDTO> applyTicketRefund(@RequestBody OrderRefundLedgerCommand command);
}
