package com.ticket.api.order.client;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * 订单服务内部接口：支付服务回写状态、AI 助手查询/创建订单。
 */
@FeignClient(name = "ticket-order-service")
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
}
