package com.ticket.trade.controller.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.converter.order.OrderAssembler;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.service.order.OrderCreationService;
import com.ticket.trade.service.order.OrderPaymentService;
import com.ticket.trade.service.order.OrderQueryService;
import com.ticket.trade.service.order.OrderRefundNotificationService;
import com.ticket.trade.service.order.OrderRefundService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 订单内部接口，路径必须与 ticket-api 的 OrderClient 完全一致。
 * 内部接口由网关屏蔽，只允许支付服务与 AI 助手调用；用户归属校验不在这里做（调用方已确认 userId）。
 */
@Tag(name = "内部-订单", description = "服务间调用，必须与 OrderClient 一致；网关不路由 /internal/**，只能直连本服务")
@RestController
@RequestMapping("/internal/orders")
@RequiredArgsConstructor
public class OrderInternalController {

    private final OrderCreationService orderCreationService;
    private final OrderPaymentService orderPaymentService;
    private final OrderRefundNotificationService orderRefundNotificationService;
    private final OrderQueryService orderQueryService;
    private final OrderRefundService orderRefundService;

    @Operation(summary = "订单详情（内部）", description = "不做用户归属校验，调用方已确认 userId")
    @GetMapping("/{orderNumber}")
    public Result<OrderDTO> getOrder(@PathVariable("orderNumber") String orderNumber) {
        return Result.ok(OrderAssembler.toDTO(orderQueryService.getOrder(orderNumber)));
    }

    @Operation(summary = "创建订单（内部）", description = "带 userId 直接下单，供支付/AI 工具调用，同样走幂等与库存扣减")
    @PostMapping
    public Result<OrderDTO> createOrder(
            @Valid
            @RequestBody OrderCreateCommand command) {
        Order order = orderCreationService.create(command);
        return Result.ok(OrderAssembler.toDTO(order));
    }

    @Operation(summary = "标记订单已支付（内部）", description = "支付回调触发；幂等，重复调用不改变状态")
    @PostMapping("/{orderNumber}/paid")
    public Result<Void> markPaid(@PathVariable("orderNumber") String orderNumber,
                                 @Valid
                                 @RequestBody OrderPaidCommand command) {
        orderPaymentService.markPaid(orderNumber, command);
        return Result.ok();
    }

    @Operation(summary = "标记订单已退款（内部）", description = "退款成功回写，同时释放库存")
    @PostMapping("/{orderNumber}/refunded")
    public Result<Void> markRefunded(@PathVariable("orderNumber") String orderNumber) {
        orderRefundNotificationService.markRefunded(orderNumber);
        return Result.ok();
    }

    @Operation(summary = "查询用户最近一笔订单（内部）", description = "AI 助手「查我的订单」用，没有订单返回 ORDER_NOT_FOUND")
    @GetMapping("/users/{userId}/latest")
    public Result<OrderDTO> getLatestOrder(@PathVariable("userId") Long userId) {
        // “没有订单”的业务判断在应用服务内（getLatest 抛 ORDER_NOT_FOUND），Controller 不重复判空
        return Result.ok(OrderAssembler.toDTO(orderQueryService.getLatest(userId)));
    }

    @Operation(summary = "按支付时间查询已支付订单（内部）", description = "票务服务补票与出票超时检查使用；时间参数为 ISO 本地时间字符串")
    @GetMapping("/paid")
    public Result<List<OrderDTO>> listPaidOrders(
            @RequestParam("fromPayTime") String fromPayTime,
            @RequestParam(value = "afterPayTime", required = false) String afterPayTime,
            @RequestParam(value = "afterOrderNumber", required = false) String afterOrderNumber,
            @RequestParam(value = "limit", defaultValue = "100") int limit) {
        LocalDateTime from = parseTime(fromPayTime, "fromPayTime");
        LocalDateTime cursor = parseTime(afterPayTime, "afterPayTime");
        return Result.ok(orderQueryService.listPaidOrders(from, cursor, afterOrderNumber, limit).stream().
                map(OrderAssembler::toDTO).
                toList());
    }

    private LocalDateTime parseTime(String value, String name) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, name + " 时间格式不正确，应为 ISO 本地时间");
        }
    }

    @Operation(summary = "写订单退款台账（内部）", description = "票务按票退款成功后调用；按 ticketRefundNo 幂等累计退款金额/张数与订单状态")
    @PostMapping("/refunds")
    public Result<OrderDTO> applyTicketRefund(@Valid
                                              @RequestBody OrderRefundLedgerCommand command) {
        return Result.ok(OrderAssembler.toDTO(orderRefundService.applyTicketRefund(command)));
    }
}
