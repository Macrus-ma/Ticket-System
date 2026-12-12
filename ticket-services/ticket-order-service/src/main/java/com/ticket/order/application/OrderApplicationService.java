package com.ticket.order.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.order.domain.model.OrderRequest;
import com.ticket.order.infrastructure.persistence.mapper.OrderRequestMapper;
import org.springframework.scheduling.annotation.Scheduled;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.repository.OrderDelayQueueRepository;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.metrics.OrderMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** 下单请求与订单状态变更。远程调用在数据库事务之外执行。 */
@Service
public class OrderApplicationService {

    private static final Logger log = LoggerFactory.getLogger(OrderApplicationService.class);

    private static final long CONFIRM_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(10);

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

    public OrderApplicationService(OrderRepository orderRepository, OrderPersistenceService persistence,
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

    public Order create(OrderCreateCommand command) {
        try {
            Order order = doCreate(command);
            orderMetrics.countCreate(OrderMetrics.RESULT_SUCCESS);
            return order;
        } catch (BusinessException e) {
            orderMetrics.countCreate(resolveCreateResult(e.getCode()));
            throw e;
        } catch (RuntimeException e) {
            orderMetrics.countCreate(OrderMetrics.RESULT_ERROR);
            throw e;
        }
    }

    private Order doCreate(OrderCreateCommand command) {
        validateTicketUsers(command);
        SeatMode seatMode = parseSeatMode(command.seatMode());
        validateSeatSelection(command, seatMode);
        Long userId = resolveUserId(command);
        String token = command.clientToken().trim();
        OrderCreateCommand normalized = new OrderCreateCommand(userId, command.programId(), command.categoryId(),
                command.quantity(), command.ticketUserIds(), token,
                command.seatNos() == null ? List.of() : command.seatNos(), seatMode.name(), command.showTimeId());
        String json = encode(normalized);
        String fingerprint = fingerprint(json);

        Optional<OrderRequest> found = requests.findByToken(userId, token);
        OrderRequest request;
        if (found.isEmpty()) {
            Optional<Order> legacy = orderRepository.findByClientToken(userId, token);
            if (legacy.isPresent()) {
                return legacy.get();
            }
            request = new OrderRequest();
            request.setOrderNumber(SnowflakeIdGenerator.getInstance().nextOrderNumber(userId));
            request.setUserId(userId);
            request.setClientToken(token);
            request.setFingerprint(fingerprint);
            request.setCommandJson(json);
            request.setState(OrderRequest.REQUESTED);
            request.setNextAttemptAt(LocalDateTime.now());
            request.setDeadlineAt(LocalDateTime.now().plusMinutes(5));
            try {
                requests.insert(request);
            } catch (DuplicateKeyException e) {
                // 并发插入撞唯一键：重查胜出者继续走幂等分支
                request = requests.findByToken(userId, token).orElseThrow(() -> e);
            }
        } else {
            request = found.get();
        }
        if (!fingerprint.equals(request.getFingerprint())) {
            throw new BusinessException(ResultCode.CONFLICT, "同一 clientToken 不能用于不同的下单参数");
        }
        if (OrderRequest.REQUESTED.equals(request.getState())) {
            advanceRequest(request, normalized, true);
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
        while (System.nanoTime() < deadline) {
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
        for (OrderRequest request : requests.findDue(OrderRequest.REQUESTED, now, 50)) {
            try {
                advanceRequest(request, decode(request), false);
            } catch (RuntimeException e) {
                log.warn("下单请求等待重试 orderNumber={}", request.getOrderNumber(), e);
            }
        }
        for (OrderRequest request : requests.findDue(OrderRequest.COMPENSATING, now, 50)) {
            try {
                compensate(request);
            } catch (RuntimeException e) {
                log.warn("下单补偿等待重试 orderNumber={}", request.getOrderNumber(), e);
            }
        }
    }

    private void advanceRequest(OrderRequest request, OrderCreateCommand command, boolean interactive) {
        LocalDateTime now = LocalDateTime.now();
        String number = request.getOrderNumber();
        if (requests.claim(number, OrderRequest.REQUESTED, now, now.plusSeconds(30)) == 0) {
            return;
        }
        if (!request.getDeadlineAt().isAfter(now)) {
            requests.transition(number, OrderRequest.REQUESTED, OrderRequest.COMPENSATING,
                    ResultCode.SERVICE_UNAVAILABLE.getCode(), now);
            return;
        }
        OrderCreateEvent event;
        try {
            List<TicketUserDTO> ticketUsers = loadAndValidateTicketUsers(
                    command.userId(), command.ticketUserIds(), command.quantity());
            ProgramDTO program = RemoteResults.requireSuccess(programClient.getProgram(command.programId()));
            if (program == null) {
                throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "节目不存在或已下架");
            }
            StockDeductResult stock = RemoteResults.requireSuccess(programClient.deductStock(
                    new StockDeductRequest(command.programId(), command.categoryId(), command.quantity(), number,
                            command.seatNos(), SeatMode.valueOf(command.seatMode()), command.showTimeId())));
            Order order = buildOrder(command, command.userId(), number, program, stock.categoryName(), stock, ticketUsers);
            event = OrderCreateEvent.from(order, command, tracing.capture());
        } catch (BusinessException e) {
            if (e.getCode() < 50000 && e.getCode() != ResultCode.TOO_MANY_REQUESTS.getCode()
                    && e.getCode() != ResultCode.REPEAT_SUBMIT.getCode()) {
                requests.transition(number, OrderRequest.REQUESTED, OrderRequest.COMPENSATING, e.getCode(), LocalDateTime.now());
                if (interactive) {
                    throw e;
                }
            }
            return;
        } catch (RuntimeException e) {
            log.warn("下单依赖暂时不可用，按原单号重试 orderNumber={}", number, e);
            return;
        }
        if (persistence.prepare(event)) {
            outboxService.dispatch(event);
        }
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
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    public void cancel(String orderNumber) {
        Order order = requireOrder(orderNumber);
        if (!order.getUserId().equals(UserContext.requireUserId())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的订单");
        }
        LocalDateTime now = LocalDateTime.now();
        order.cancel(now);
        if (!persistence.cancel(order, now, false)) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化，请刷新后重试");
        }
    }

    public void markPaid(String orderNumber, LocalDateTime payTime) {
        Order order = requireOrder(orderNumber);
        if (order.isPaid() || order.isRefunded()) {
            return;
        }
        LocalDateTime actualPayTime = payTime == null ? LocalDateTime.now() : payTime;
        order.pay(actualPayTime);
        if (!persistence.markPaid(order, actualPayTime) && !requireOrder(orderNumber).isPaid()) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化");
        }
    }

    public void markRefunded(String orderNumber) {
        Order order = requireOrder(orderNumber);
        if (order.isRefunded() || order.getStatus() == OrderStatus.CANCEL) {
            return;
        }
        order.refund();
        if (!persistence.markRefunded(order) && !requireOrder(orderNumber).isRefunded()) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化，无法退款");
        }
    }

    /** 创建支付单（支付服务按 orderNumber 幂等，重复调用返回同一张支付单） */
    public PayBillDTO createPayment(String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = requireOrder(orderNumber);
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的订单");
        }
        if (order.getStatus() != OrderStatus.NO_PAY
                || (order.getExpireAt() != null && !order.getExpireAt().isAfter(LocalDateTime.now()))) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "只有未过期的待支付订单可以发起支付");
        }
        String subject = order.getProgramTitle() == null || order.getProgramTitle().isBlank()
                ? "票务订单" : order.getProgramTitle();
        return RemoteResults.requireSuccess(payClient.createPayment(
                new PayCreateCommand(orderNumber, userId, order.getTotalAmount(), subject)));
    }

    private Order requireOrder(String orderNumber) {
        return orderRepository.findByOrderNumber(orderNumber)
                .orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND, "订单不存在"));
    }

    /**
     * 把业务异常码映射成固定的指标标签。
     * 只保留 success / status_invalid / stock_short / duplicate / error 五个值，
     * 不做“按异常码一码一标签”，否则指标基数会随错误码增长而失控。
     */
    private String resolveCreateResult(int code) {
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

    private Long resolveUserId(OrderCreateCommand command) {
        // 内部接口（AI 助手）允许由命令携带 userId；对外接口必须来自网关 Header，防止伪造
        return command.userId() != null ? command.userId() : UserContext.requireUserId();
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
    private List<TicketUserDTO> loadAndValidateTicketUsers(Long userId, List<Long> ticketUserIds, Integer quantity) {
        List<TicketUserDTO> owned = RemoteResults.requireSuccess(userClient.listTicketUsers(userId));
        if (owned == null || owned.isEmpty()) {
            throw new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "请先添加购票人");
        }
        List<TicketUserDTO> selected = new ArrayList<>(quantity);
        for (Long ticketUserId : ticketUserIds) {
            TicketUserDTO matched = owned.stream()
                    .filter(dto -> ticketUserId.equals(dto.id()))
                    .findFirst()
                    .orElseThrow(() -> new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "存在不属于当前用户的购票人"));
            selected.add(matched);
        }
        return selected;
    }

    private Order buildOrder(OrderCreateCommand command, Long userId, String orderNumber, ProgramDTO program,
                             String categoryName, StockDeductResult stock, List<TicketUserDTO> ticketUsers) {
        Order order = new Order();
        order.setOrderNumber(orderNumber);
        order.setClientToken(command.clientToken().trim());
        order.setUserId(userId);
        order.setProgramId(command.programId());
        order.setProgramTitle(program.title() == null ? "" : program.title());
        order.setVenueName(program.venueName() == null ? "" : program.venueName());
        order.setShowTimeId(stock.showTimeId());
        order.setShowTime(stock.showTime());
        order.setTotalAmount(stock.totalAmount());
        order.setStatus(OrderStatus.NO_PAY);
        // 落库时审计字段由 BasePO 自动填充，这里补上是为了创建响应里也能带回创建时间
        order.setCreateTime(LocalDateTime.now());
        order.setItems(List.of(new OrderItem(command.categoryId(), categoryName, stock.unitPrice(), command.quantity())));

        List<OrderTicketUser> tickets = new ArrayList<>(ticketUsers.size());
        List<SeatDTO> seats = stock.seats() == null ? List.of() : stock.seats();
        for (int index = 0; index < ticketUsers.size(); index++) {
            TicketUserDTO ticketUser = ticketUsers.get(index);
            String seatInfo = index < seats.size()
                    ? buildSeatInfo(seats.get(index))
                    : buildSeatInfo(categoryName, index + 1);
            tickets.add(new OrderTicketUser(ticketUser.id(), ticketUser.name(),
                    maskIdNumber(ticketUser.idNumber()), seatInfo));
        }
        order.setTickets(tickets);
        return order;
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
            return SeatMode.valueOf(seatMode.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的选座模式：" + seatMode);
        }
    }

    private void validateSeatSelection(OrderCreateCommand command, SeatMode seatMode) {
        if (seatMode == SeatMode.SPECIFIC) {
            if (command.seatNos() == null || command.seatNos().size() != command.quantity()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "选座数量必须与购票数量一致");
            }
            if (command.seatNos().stream().distinct().count() != command.seatNos().size()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "座位号不能重复");
            }
        }
        if (seatMode == SeatMode.NONE && command.seatNos() != null && !command.seatNos().isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不选座模式下不能提交座位号");
        }
    }

    /** 证件号只保留前 3 后 4，订单库不保存可用于还原身份的完整证件号 */
    private String maskIdNumber(String idNumber) {
        if (idNumber == null || idNumber.length() <= 7) {
            return idNumber == null ? "" : idNumber;
        }
        return idNumber.substring(0, 3) + "********" + idNumber.substring(idNumber.length() - 4);
    }

    /** 座位信息由票档名 + 序号生成快照，真实选座系统接入后替换这里即可 */
    private String buildSeatInfo(String categoryName, int index) {
        return String.format("%s-%02d排-%02d座", categoryName, (index - 1) / 10 + 1, (index - 1) % 10 + 1);
    }
}
