package com.ticket.order.interfaces.rest;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.application.OrderApplicationService;
import com.ticket.order.application.OrderQueryService;
import com.ticket.order.domain.model.Order;
import com.ticket.order.interfaces.assembler.OrderAssembler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 订单内部接口，路径必须与 ticket-api 的 OrderClient 完全一致。
 * 内部接口由网关屏蔽，只允许支付服务与 AI 助手调用；用户归属校验不在这里做（调用方已确认 userId）。
 */
@RestController
@RequestMapping("/internal/orders")
public class OrderInternalController {

    private final OrderApplicationService orderApplicationService;
    private final OrderQueryService orderQueryService;

    public OrderInternalController(OrderApplicationService orderApplicationService, OrderQueryService orderQueryService) {
        this.orderApplicationService = orderApplicationService;
        this.orderQueryService = orderQueryService;
    }

    @GetMapping("/{orderNumber}")
    public Result<OrderDTO> getOrder(@PathVariable("orderNumber") String orderNumber) {
        return Result.ok(OrderAssembler.toDTO(orderQueryService.getOrder(orderNumber)));
    }

    @PostMapping
    public Result<OrderDTO> createOrder(@RequestBody OrderCreateCommand command) {
        Order order = orderApplicationService.create(command);
        return Result.ok(OrderAssembler.toDTO(order));
    }

    @PostMapping("/{orderNumber}/paid")
    public Result<Void> markPaid(@PathVariable("orderNumber") String orderNumber,
                                 @RequestBody(required = false) OrderPaidCommand command) {
        orderApplicationService.markPaid(orderNumber, command == null ? null : command.payTime());
        return Result.ok();
    }

    @PostMapping("/{orderNumber}/refunded")
    public Result<Void> markRefunded(@PathVariable("orderNumber") String orderNumber) {
        orderApplicationService.markRefunded(orderNumber);
        return Result.ok();
    }

    @GetMapping("/users/{userId}/latest")
    public Result<OrderDTO> getLatestOrder(@PathVariable("userId") Long userId) {
        Order order = orderQueryService.getLatest(userId);
        if (order == null) {
            throw new BusinessException(ResultCode.ORDER_NOT_FOUND, "该用户还没有订单");
        }
        return Result.ok(OrderAssembler.toDTO(order));
    }
}
