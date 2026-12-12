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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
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
@Tag(name = "内部-订单", description = "服务间调用，必须与 OrderClient 一致；网关不路由 /internal/**，只能直连本服务")
@RestController
@RequestMapping("/internal/orders")
public class OrderInternalController {

    private final OrderApplicationService orderApplicationService;
    private final OrderQueryService orderQueryService;

    public OrderInternalController(OrderApplicationService orderApplicationService, OrderQueryService orderQueryService) {
        this.orderApplicationService = orderApplicationService;
        this.orderQueryService = orderQueryService;
    }

    @Operation(summary = "订单详情（内部）", description = "不做用户归属校验，调用方已确认 userId")
    @GetMapping("/{orderNumber}")
    public Result<OrderDTO> getOrder(@PathVariable("orderNumber") String orderNumber) {
        return Result.ok(OrderAssembler.toDTO(orderQueryService.getOrder(orderNumber)));
    }

    @Operation(summary = "创建订单（内部）", description = "带 userId 直接下单，供支付/AI 工具调用，同样走幂等与库存扣减")
    @PostMapping
    public Result<OrderDTO> createOrder(@Valid @RequestBody OrderCreateCommand command) {
        Order order = orderApplicationService.create(command);
        return Result.ok(OrderAssembler.toDTO(order));
    }

    @Operation(summary = "标记订单已支付（内部）", description = "支付回调触发；幂等，重复调用不改变状态")
    @PostMapping("/{orderNumber}/paid")
    public Result<Void> markPaid(@PathVariable("orderNumber") String orderNumber,
                                 @RequestBody(required = false) OrderPaidCommand command) {
        orderApplicationService.markPaid(orderNumber, command == null ? null : command.payTime());
        return Result.ok();
    }

    @Operation(summary = "标记订单已退款（内部）", description = "退款成功回写，同时释放库存")
    @PostMapping("/{orderNumber}/refunded")
    public Result<Void> markRefunded(@PathVariable("orderNumber") String orderNumber) {
        orderApplicationService.markRefunded(orderNumber);
        return Result.ok();
    }

    @Operation(summary = "查询用户最近一笔订单（内部）", description = "AI 助手「查我的订单」用，没有订单返回 ORDER_NOT_FOUND")
    @GetMapping("/users/{userId}/latest")
    public Result<OrderDTO> getLatestOrder(@PathVariable("userId") Long userId) {
        Order order = orderQueryService.getLatest(userId);
        if (order == null) {
            throw new BusinessException(ResultCode.ORDER_NOT_FOUND, "该用户还没有订单");
        }
        return Result.ok(OrderAssembler.toDTO(order));
    }
}
