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

    @GetMapping("/internal/orders/{orderNumber}")
    Result<OrderDTO> getOrder(@PathVariable("orderNumber") String orderNumber);

    @PostMapping("/internal/orders")
    Result<OrderDTO> createOrder(@RequestBody OrderCreateCommand command);

    @PostMapping("/internal/orders/{orderNumber}/paid")
    Result<Void> markPaid(@PathVariable("orderNumber") String orderNumber, @RequestBody OrderPaidCommand command);

    @PostMapping("/internal/orders/{orderNumber}/refunded")
    Result<Void> markRefunded(@PathVariable("orderNumber") String orderNumber);

    @GetMapping("/internal/orders/users/{userId}/latest")
    Result<OrderDTO> getLatestOrder(@PathVariable("userId") Long userId);
}
