package com.ticket.trade.controller.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.UserContext;
import com.ticket.trade.converter.order.OrderAssembler;
import com.ticket.trade.dto.order.CreateOrderRequest;
import com.ticket.trade.dto.order.OrderAdmissionContext;
import com.ticket.trade.dto.order.OrderPage;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.service.order.OrderCancellationService;
import com.ticket.trade.service.order.OrderCreationService;
import com.ticket.trade.service.order.OrderPaymentService;
import com.ticket.trade.service.order.OrderQueryService;
import com.ticket.trade.vo.order.OrderStatusResponse;
import com.ticket.trade.vo.order.PayInfoResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 订单对外接口。只做参数接收、调用应用服务、组装响应，业务规则全部在ServiceImpl 和业务规则类。
 */
@Tag(name = "订单服务", description = "下单、我的订单、取消、发起支付、状态轮询")
@RestController
@RequestMapping("/order/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderCreationService orderCreationService;
    private final OrderCancellationService orderCancellationService;
    private final OrderPaymentService orderPaymentService;
    private final OrderQueryService orderQueryService;

    @Operation(summary = "创建订单",
            description = "clientToken 幂等去重；扣减库存（可选指定座位/自动配座）后返回订单，异步落单时 pending=true 需轮询详情")
    @PostMapping
    public Result<OrderDTO> create(
            @Valid
            @RequestBody CreateOrderRequest request,
            @RequestHeader(value = CommonConstants.HEADER_CLIENT_IP, required = false) String clientIp,
            @RequestHeader(value = CommonConstants.HEADER_DEVICE_ID, required = false) String deviceId) {
        // 对外下单由服务使用认证上下文中的用户 ID。
        OrderCreateCommand command = new OrderCreateCommand(
                null,
                request.programId(),
                request.categoryId(),
                request.quantity(),
                request.ticketUserIds(),
                request.clientToken(),
                request.seatNos(),
                request.seatMode(), request.showTimeId());
        OrderAdmissionContext context = new OrderAdmissionContext(
                request.captchaId(), request.captchaCode(), deviceId, clientIp);
        Order order = orderCreationService.create(command, context);
        return Result.ok(OrderAssembler.toDTO(order));
    }

    @Operation(summary = "我的订单分页", description = "按状态筛选，size 最大 100")
    @GetMapping
    public Result<PageResult<OrderDTO>> list(@RequestParam(value = "status", required = false) Integer status,
                                             @RequestParam(value = "page", defaultValue = "1") int page,
                                             @RequestParam(value = "size", defaultValue = "10") int size) {
        Long userId = UserContext.requireUserId();
        OrderPage orderPage = orderQueryService.pageMine(userId, status, page, size);
        return Result.ok(OrderAssembler.toPageResult(orderPage));
    }

    @Operation(summary = "订单详情", description = "只能查自己的订单，异步落单未完成时 pending=true")
    @GetMapping("/{orderNumber}")
    public Result<OrderDTO> detail(@PathVariable("orderNumber") String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = orderQueryService.getOwnedOrder(orderNumber, userId);
        return Result.ok(OrderAssembler.toDTO(order));
    }

    @Operation(summary = "取消订单", description = "释放库存与锁定座位，已支付订单需走退款")
    @PostMapping("/{orderNumber}/cancel")
    public Result<Void> cancel(@PathVariable("orderNumber") String orderNumber) {
        orderCancellationService.cancel(orderNumber);
        return Result.ok();
    }

    @Operation(summary = "发起支付", description = "创建（或复用）支付单，返回支付渠道与跳转参数")
    @PostMapping("/{orderNumber}/pay")
    public Result<PayInfoResponse> pay(@PathVariable("orderNumber") String orderNumber) {
        PayBillDTO payBill = orderPaymentService.createPayment(orderNumber);
        return Result.ok(OrderAssembler.toPayInfo(payBill));
    }

    @Operation(summary = "订单状态轮询", description = "前端支付后轮询用；只返回状态相关字段")
    @GetMapping("/{orderNumber}/status")
    public Result<OrderStatusResponse> status(@PathVariable("orderNumber") String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = orderQueryService.getOwnedStatus(orderNumber, userId);
        return Result.ok(OrderAssembler.toStatusResponse(order));
    }
}
