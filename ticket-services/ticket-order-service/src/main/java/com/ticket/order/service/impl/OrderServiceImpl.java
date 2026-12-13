package com.ticket.order.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.order.application.OrderOutboxService;
import com.ticket.order.application.OrderPersistenceService;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderRequest;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.metrics.OrderMetrics;
import com.ticket.order.infrastructure.persistence.mapper.OrderRequestMapper;
import com.ticket.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 下单请求与订单状态变更。远程调用在数据库事务之外执行。 */
@Service
public class OrderServiceImpl implements OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderServiceImpl.class);

    private static final long CONFIRM_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
    private static final int REQUEST_BATCH_SIZE = 50;
    private static final String ORDER_STATE_CHANGED = "订单状态已变化";

    private final OrderRepository orderRepository;
    private final OrderPersistenceService persistence;
    private final OrderRequestMapper requests;
    private final UserClient userClient;
    private final ProgramClient programClient;
    private final PayClient payClient;
    private final OrderOutboxService outboxService;
    private final OrderMetrics orderMetrics;
    private final ObjectMapper objectMapper;
    private final TaskTracing tracing;
    private final long confirmTimeoutMs;

    public OrderServiceImpl(OrderRepository orderRepository, OrderPersistenceService persistence,
                            OrderRequestMapper requests, UserClient userClient, ProgramClient programClient,
                            PayClient payClient, OrderOutboxService outboxService, OrderMetrics orderMetrics,
                            ObjectMapper objectMapper, TaskTracing tracing,
                            @Value("${ticket.order.async.confirm-timeout-ms:200}") long confirmTimeoutMs) {
        this.orderRepository = orderRepository;
        this.persistence = persistence;
        this.requests = requests;
        this.userClient = userClient;
        this.programClient = programClient;
        this.payClient = payClient;
        this.outboxService = outboxService;
        this.orderMetrics = orderMetrics;
        this.objectMapper = objectMapper;
        this.tracing = tracing;
        this.confirmTimeoutMs = confirmTimeoutMs;
    }

    @Override
    public Order create(OrderCreateCommand command) {
        try {
            Order order = doCreate(command);
            orderMetrics.countCreate(OrderMetrics.RESULT_SUCCESS);
            return order;
        } catch (BusinessException e) {
            orderMetrics.countCreate(createResult(e.getCode()));
            throw e;
        } catch (RuntimeException e) {
            orderMetrics.countCreate(OrderMetrics.RESULT_ERROR);
            throw e;
        }
    }

    private Order doCreate(OrderCreateCommand command) {
        OrderCreateCommand normalized = normalize(command);
        String json = encode(normalized);
        String fingerprint = fingerprint(json);

        Long userId = normalized.userId();
        String token = normalized.clientToken();
        Optional<OrderRequest> existing = requests.findByToken(userId, token);
        if (existing.isPresent()) {
            return continueCreation(existing.get(), normalized, fingerprint);
        }
        Optional<Order> legacy = orderRepository.findByClientToken(userId, token);
        if (legacy.isPresent()) {
            return legacy.get();
        }
        OrderRequest request = saveRequest(userId, token, json, fingerprint);
        return continueCreation(request, normalized, fingerprint);
    }

    private OrderRequest saveRequest(Long userId, String token, String json, String fingerprint) {
        LocalDateTime now = LocalDateTime.now();
        OrderRequest request = new OrderRequest();
        request.setOrderNumber(SnowflakeIdGenerator.getInstance().nextOrderNumber(userId));
        request.setUserId(userId);
        request.setClientToken(token);
        request.setFingerprint(fingerprint);
        request.setCommandJson(json);
        request.setState(OrderRequest.REQUESTED);
        request.setNextAttemptAt(now);
        request.setDeadlineAt(now.plusMinutes(5));
        try {
            requests.insert(request);
        } catch (DuplicateKeyException e) {
            // 同一用户并发提交时，用成功插入的请求继续幂等校验。
            return requests.findByToken(userId, token).orElseThrow(() -> e);
        }
        return request;
    }

    private Order continueCreation(OrderRequest request, OrderCreateCommand command, String fingerprint) {
        if (!fingerprint.equals(request.getFingerprint())) {
            throw new BusinessException(ResultCode.CONFLICT, "同一 clientToken 不能用于不同的下单参数");
        }
        if (OrderRequest.REQUESTED.equals(request.getState())) {
            advanceRequest(request, () -> command, true);
        }
        return readCreated(request);
    }

    /**
     * 读己之写：异步落单后最多等 {@code confirm-timeout-ms} 确认落库，查到了返回持久化订单（pending=false），
     * 查不到再返回 pending，客户端自行轮询。超时关 0 时跳过等待，等价于「只等 broker ack」。
     */
    private Order readCreated(OrderRequest request) {
        Optional<Order> persisted = orderRepository.findByOrderNumber(request.getOrderNumber());
        if (persisted.isEmpty() && confirmTimeoutMs > 0) {
            persisted = awaitCreated(request.getOrderNumber());
        }
        return persisted.orElseGet(request::pendingOrder);
    }

    private Optional<Order> awaitCreated(String orderNumber) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(confirmTimeoutMs);
        while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
            LockSupport.parkNanos(CONFIRM_POLL_NANOS);
            Optional<Order> order = orderRepository.findByOrderNumber(orderNumber);
            if (order.isPresent()) {
                return order;
            }
        }
        return Optional.empty();
    }

    @Scheduled(fixedDelayString = "${ticket.order.request-retry-interval-ms:1000}")
    public void retryRequests() {
        LocalDateTime now = LocalDateTime.now();
        retryDueRequests(OrderRequest.REQUESTED, now, request -> advanceRequest(request, () -> decode(request), false));
        retryDueRequests(OrderRequest.COMPENSATING, now, this::compensate);
    }

    private void retryDueRequests(String state, LocalDateTime now, Consumer<OrderRequest> retry) {
        for (OrderRequest request : requests.findDue(state, now, REQUEST_BATCH_SIZE)) {
            try {
                retry.accept(request);
            } catch (RuntimeException e) {
                // 认领时已持久化下一次执行时间，单笔失败由后续调度重试。
                log.warn("下单任务执行失败，等待重试 orderNumber={} state={}", request.getOrderNumber(), state, e);
            }
        }
    }

    private void advanceRequest(OrderRequest request, Supplier<OrderCreateCommand> command, boolean interactive) {
        LocalDateTime now = LocalDateTime.now();
        String number = request.getOrderNumber();
        if (requests.claim(number, OrderRequest.REQUESTED, now, now.plusSeconds(30)) == 0) {
            return;
        }
        if (!request.getDeadlineAt().isAfter(now)) {
            startCompensation(number, ResultCode.SERVICE_UNAVAILABLE.getCode(), now);
            return;
        }
        OrderCreateEvent event;
        try {
            event = reserveStock(number, command.get());
        } catch (BusinessException e) {
            if (isRetryable(e.getCode())) {
                throw e;
            }
            startCompensation(number, e.getCode(), LocalDateTime.now());
            if (interactive) {
                throw e;
            }
            return;
        }
        if (persistence.prepare(event)) {
            outboxService.dispatch(event);
        }
    }

    private boolean isRetryable(int code) {
        return code >= ResultCode.BUSINESS_ERROR.getCode()
                || code == ResultCode.TOO_MANY_REQUESTS.getCode()
                || code == ResultCode.REPEAT_SUBMIT.getCode();
    }

    private void startCompensation(String orderNumber, int failureCode, LocalDateTime now) {
        requests.transition(orderNumber, OrderRequest.REQUESTED, OrderRequest.COMPENSATING, failureCode, now);
    }

    private OrderCreateEvent reserveStock(String orderNumber, OrderCreateCommand command) {
        List<TicketUserDTO> ticketUsers = loadAndValidateTicketUsers(command.userId(), command.ticketUserIds());
        ProgramDTO program = Objects.requireNonNull(RemoteResults.requireSuccess(programClient.getProgram(command.programId())),
                "节目服务成功响应缺少节目数据");
        StockDeductRequest stockRequest = new StockDeductRequest(command.programId(), command.categoryId(), command.quantity(),
                orderNumber, command.seatNos(), SeatMode.valueOf(command.seatMode()), command.showTimeId());
        StockDeductResult stock = Objects.requireNonNull(RemoteResults.requireSuccess(programClient.deductStock(stockRequest)),
                "库存服务成功响应缺少扣减结果");
        Order order = buildOrder(command, orderNumber, program, stock, ticketUsers);
        return OrderCreateEvent.from(order, command, tracing.capture());
    }

    private void compensate(OrderRequest request) {
        LocalDateTime now = LocalDateTime.now();
        String number = request.getOrderNumber();
        if (requests.claim(number, OrderRequest.COMPENSATING, now, now.plusSeconds(15)) == 0) {
            return;
        }
        OrderCreateCommand command = decode(request);
        RemoteResults.requireSuccess(programClient.releaseStock(new StockReleaseRequest(
                command.programId(), command.categoryId(), command.quantity(), number)));
        requests.transition(number, OrderRequest.COMPENSATING, OrderRequest.FAILED, request.getFailureCode(), LocalDateTime.now());
    }

    private String encode(OrderCreateCommand command) {
        try {
            return objectMapper.writeValueAsString(command);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法保存下单请求", e);
        }
    }

    private OrderCreateCommand decode(OrderRequest request) {
        try {
            return objectMapper.readValue(request.getCommandJson(), OrderCreateCommand.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取下单请求", e);
        }
    }

    private String fingerprint(String json) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    @Override
    public void cancel(String orderNumber) {
        Order order = requireOwnedOrder(orderNumber);
        LocalDateTime now = LocalDateTime.now();
        order.cancel(now);
        if (!persistence.cancel(order, now, false)) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, ORDER_STATE_CHANGED + "，请刷新后重试");
        }
    }

    @Override
    public void markPaid(String orderNumber, LocalDateTime payTime) {
        Order order = requireOrder(orderNumber);
        if (order.isPaid() || order.isRefunded()) {
            return;
        }
        LocalDateTime actualPayTime = payTime == null ? LocalDateTime.now() : payTime;
        order.pay(actualPayTime);
        if (!persistence.markPaid(order, actualPayTime) && !requireOrder(orderNumber).isPaid()) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, ORDER_STATE_CHANGED);
        }
    }

    @Override
    public void markRefunded(String orderNumber) {
        Order order = requireOrder(orderNumber);
        if (order.isRefunded() || order.getStatus() == OrderStatus.CANCEL) {
            return;
        }
        order.refund();
        if (!persistence.markRefunded(order) && !requireOrder(orderNumber).isRefunded()) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, ORDER_STATE_CHANGED + "，无法退款");
        }
    }

    /** 创建支付单（支付服务按 orderNumber 幂等，重复调用返回同一张支付单） */
    @Override
    public PayBillDTO createPayment(String orderNumber) {
        Order order = requireOwnedOrder(orderNumber);
        if (order.getStatus() != OrderStatus.NO_PAY
                || (order.getExpireAt() != null && !order.getExpireAt().isAfter(LocalDateTime.now()))) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "只有未过期的待支付订单可以发起支付");
        }
        String subject = order.getProgramTitle() == null || order.getProgramTitle().isBlank()
                ? "票务订单" : order.getProgramTitle();
        PayCreateCommand payment = new PayCreateCommand(orderNumber, order.getUserId(), order.getTotalAmount(), subject);
        return Objects.requireNonNull(RemoteResults.requireSuccess(payClient.createPayment(payment)),
                "支付服务成功响应缺少支付单数据");
    }

    private Order requireOwnedOrder(String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = requireOrder(orderNumber);
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的订单");
        }
        return order;
    }

    private Order requireOrder(String orderNumber) {
        return orderRepository.findByOrderNumber(orderNumber).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
    }

    /**
     * 把业务异常码映射成固定的指标标签。
     * 只保留 success / status_invalid / stock_short / duplicate / error 五个值，
     * 不做“按异常码一码一标签”，否则指标基数会随错误码增长而失控。
     */
    private String createResult(int code) {
        if (code == ResultCode.STOCK_NOT_ENOUGH.getCode()) {
            return OrderMetrics.RESULT_STOCK_SHORT;
        }
        if (code == ResultCode.REPEAT_SUBMIT.getCode() || code == ResultCode.CONFLICT.getCode()) {
            return OrderMetrics.RESULT_DUPLICATE;
        }
        if (code == ResultCode.ORDER_STATUS_INVALID.getCode()) {
            return OrderMetrics.RESULT_STATUS_INVALID;
        }
        return OrderMetrics.RESULT_ERROR;
    }

    private OrderCreateCommand normalize(OrderCreateCommand command) {
        validateTicketUsers(command);
        SeatMode seatMode = parseSeatMode(command.seatMode());
        List<String> seats = command.seatNos() == null ? List.of() : command.seatNos();
        validateSeatSelection(seats, command.quantity(), seatMode);
        Long userId = command.userId() == null ? UserContext.requireUserId() : command.userId();
        return new OrderCreateCommand(userId, command.programId(), command.categoryId(), command.quantity(),
                command.ticketUserIds(), command.clientToken().trim(), seats, seatMode.name(), command.showTimeId());
    }

    /**
     * 跨字段业务规则：字段级约束（非空、数量范围、token 长度）已由入口 {@code @Valid} 校验，
     * 这里只校验字段之间的关系，不重复判空。
     */
    private void validateTicketUsers(OrderCreateCommand command) {
        if (command.ticketUserIds().size() != command.quantity()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人数量必须与购票数量一致");
        }
        if (new HashSet<>(command.ticketUserIds()).size() != command.ticketUserIds().size()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人不能重复");
        }
    }

    /** 校验购票人全部属于当前用户，避免伪造他人实名信息下单 */
    private List<TicketUserDTO> loadAndValidateTicketUsers(Long userId, List<Long> ticketUserIds) {
        List<TicketUserDTO> owned = Objects.requireNonNull(RemoteResults.requireSuccess(userClient.listTicketUsers(userId)),
                "用户服务成功响应缺少购票人列表");
        if (owned.isEmpty()) {
            throw new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "请先添加购票人");
        }
        List<TicketUserDTO> selected = new ArrayList<>(ticketUserIds.size());
        for (Long ticketUserId : ticketUserIds) {
            TicketUserDTO matched = owned.stream().
                    filter(dto -> dto.id().equals(ticketUserId)).
                    findFirst().
                    orElseThrow(() -> new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "存在不属于当前用户的购票人"));
            selected.add(matched);
        }
        return selected;
    }

    private Order buildOrder(OrderCreateCommand command, String orderNumber, ProgramDTO program,
                             StockDeductResult stock, List<TicketUserDTO> ticketUsers) {
        Order order = new Order();
        order.setOrderNumber(orderNumber);
        order.setClientToken(command.clientToken());
        order.setUserId(command.userId());
        order.setProgramId(command.programId());
        order.setProgramTitle(program.title() == null ? "" : program.title());
        order.setVenueName(program.venueName() == null ? "" : program.venueName());
        order.setShowTimeId(stock.showTimeId());
        order.setShowTime(stock.showTime());
        order.setTotalAmount(stock.totalAmount());
        order.setStatus(OrderStatus.NO_PAY);
        // 落库时审计字段由 BasePO 自动填充，这里补上是为了创建响应里也能带回创建时间
        order.setCreateTime(LocalDateTime.now());
        order.setItems(List.of(new OrderItem(command.categoryId(), stock.categoryName(), stock.unitPrice(), command.quantity())));
        order.setTickets(buildTicketSnapshots(ticketUsers, stock.seats(), stock.categoryName()));
        return order;
    }

    private List<OrderTicketUser> buildTicketSnapshots(List<TicketUserDTO> ticketUsers, List<SeatDTO> seats,
                                                       String categoryName) {
        List<OrderTicketUser> tickets = new ArrayList<>(ticketUsers.size());
        for (int index = 0; index < ticketUsers.size(); index++) {
            TicketUserDTO ticketUser = ticketUsers.get(index);
            String seatInfo = index < seats.size()
                    ? buildSeatInfo(seats.get(index))
                    : buildSeatInfo(categoryName, index + 1);
            tickets.add(new OrderTicketUser(ticketUser.id(), ticketUser.name(), ticketUser.idNumber(), seatInfo));
        }
        return tickets;
    }

    /** 选座模式下使用节目服务返回的真实座位快照；不选座时退化为按序号生成展示文本 */
    private String buildSeatInfo(SeatDTO seat) {
        return String.format("%s-%02d排-%02d座", seat.area(), seat.rowNo(), seat.colNo());
    }

    private SeatMode parseSeatMode(String seatMode) {
        if (seatMode == null || seatMode.isBlank()) {
            return SeatMode.NONE;
        }
        try {
            return SeatMode.valueOf(seatMode.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的选座模式：" + seatMode);
        }
    }

    private void validateSeatSelection(List<String> seats, int quantity, SeatMode seatMode) {
        if (seatMode == SeatMode.NONE && !seats.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不选座模式下不能提交座位号");
        }
        if (seatMode != SeatMode.SPECIFIC) {
            return;
        }
        if (seats.size() != quantity) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "选座数量必须与购票数量一致");
        }
        if (new HashSet<>(seats).size() != seats.size()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "座位号不能重复");
        }
    }

    /** 无座位快照时按票档名和购票顺序展示。 */
    private String buildSeatInfo(String categoryName, int index) {
        return String.format("%s-%02d排-%02d座", categoryName, (index - 1) / 10 + 1, (index - 1) % 10 + 1);
    }
}
