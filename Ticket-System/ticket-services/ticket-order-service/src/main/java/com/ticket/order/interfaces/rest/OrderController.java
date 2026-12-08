package com.ticket.order.interfaces.rest;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.order.application.OrderApplicationService;
import com.ticket.order.application.OrderQueryService;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderPage;
import com.ticket.order.interfaces.assembler.OrderAssembler;
import com.ticket.order.interfaces.dto.CreateOrderRequest;
import com.ticket.order.interfaces.dto.OrderStatusResponse;
import com.ticket.order.interfaces.dto.PayInfoResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 订单对外接口。只做参数接收、调用应用服务、组装响应，业务规则全部在应用/领域层。
 */
@RestController
@RequestMapping("/order/orders")
public class OrderController {

    private final OrderApplicationService orderApplicationService;
    private final OrderQueryService orderQueryService;

    public OrderController(OrderApplicationService orderApplicationService, OrderQueryService orderQueryService) {
        this.orderApplicationService = orderApplicationService;
        this.orderQueryService = orderQueryService;
    }

    @PostMapping
    public Result<OrderDTO> create(@Valid @RequestBody CreateOrderRequest request) {
        // userId 传 null，由应用服务强制从网关 Header 取，避免对外接口被请求体伪造
        OrderCreateCommand command = new OrderCreateCommand(
                null,
                request.programId(),
                request.categoryId(),
                request.quantity(),
                request.ticketUserIds(),
                request.clientToken(),
                request.seatNos(),
                request.seatMode());
        return Result.ok(OrderAssembler.toDTO(orderApplicationService.create(command)));
    }

    @GetMapping
    public Result<PageResult<OrderDTO>> list(@RequestParam(value = "status", required = false) Integer status,
                                             @RequestParam(value = "page", defaultValue = "1") int page,
                                             @RequestParam(value = "size", defaultValue = "10") int size) {
        Long userId = UserContext.requireUserId();
        OrderPage orderPage = orderQueryService.pageMine(userId, status, page, size);
        return Result.ok(OrderAssembler.toPageResult(orderPage, Math.max(page, 1), Math.min(Math.max(size, 1), 100)));
    }

    @GetMapping("/{orderNumber}")
    public Result<OrderDTO> detail(@PathVariable("orderNumber") String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = orderQueryService.getOwnedOrder(orderNumber, userId);
        return Result.ok(OrderAssembler.toDTO(order));
    }

    @PostMapping("/{orderNumber}/cancel")
    public Result<Void> cancel(@PathVariable("orderNumber") String orderNumber) {
        orderApplicationService.cancel(orderNumber);
        return Result.ok();
    }

    @PostMapping("/{orderNumber}/pay")
    public Result<PayInfoResponse> pay(@PathVariable("orderNumber") String orderNumber) {
        PayBillDTO payBill = orderApplicationService.createPayment(orderNumber);
        return Result.ok(OrderAssembler.toPayInfo(payBill));
    }

    @GetMapping("/{orderNumber}/status")
    public Result<OrderStatusResponse> status(@PathVariable("orderNumber") String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = orderQueryService.getOwnedOrder(orderNumber, userId);
        return Result.ok(OrderAssembler.toStatusResponse(order));
    }
}
