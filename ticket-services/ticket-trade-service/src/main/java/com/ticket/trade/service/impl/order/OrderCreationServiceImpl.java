package com.ticket.trade.service.impl.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.trade.converter.order.OrderAssembler;
import com.ticket.trade.dto.order.OrderAdmissionContext;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderRequest;
import com.ticket.trade.mapper.order.OrderRequestMapper;
import com.ticket.trade.metrics.order.OrderMetrics;
import com.ticket.trade.repository.order.OrderDelayQueueRepository;
import com.ticket.trade.repository.order.OrderRepository;
import com.ticket.trade.service.order.OrderCreationService;
import com.ticket.trade.service.order.OrderReservationService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 按用户和幂等键推进下单请求。
 * <p>
 * 下单准入（风控、实名限购）与票务已合并到本进程，不再属于远程步骤；
 * 用户购票人校验与节目库存预占仍是远程调用，补偿在数据库事务之外执行。
 * 准入结果先提交票务库，再推进订单请求。只有已通过准入的请求才能恢复扣库存。
 * </p>
 */
@Service
public class OrderCreationServiceImpl implements OrderCreationService {

    private static final Logger log = LoggerFactory.getLogger(OrderCreationServiceImpl.class);
    private static final int REQUEST_BATCH_SIZE = 50;
    private static final int CLAIM_SECONDS = 30;

    private enum Attempt {
        LEASE_HELD,
        EXISTING_REQUEST,
        RETRY
    }

    private final SeatHold seatHold;
    private final OrderMetrics orderMetrics;
    private final OrderRepository orderRepository;
    private final OrderPersistenceService orderPersistenceService;
    private final OrderRequestMapper orderRequestMapper;
    private final OrderReservationService orderReservationService;
    private final OrderAdmissionService admissionService;
    private final OrderDelayQueueRepository orderDelayQueueRepository;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final Timer admissionTimer;
    private final Timer reserveTimer;
    private final Timer saveTimer;
    private final Timer readTimer;

    public OrderCreationServiceImpl(OrderRepository orderRepository, OrderPersistenceService orderPersistenceService,
                                OrderRequestMapper orderRequestMapper, OrderReservationService orderReservationService,
                                OrderAdmissionService admissionService,
                                OrderDelayQueueRepository orderDelayQueueRepository,
                                ObjectMapper objectMapper,
                                MeterRegistry meterRegistry, OrderMetrics orderMetrics, SeatHold seatHold) {
        this.seatHold = seatHold;
        this.orderMetrics = orderMetrics;
        this.orderRepository = orderRepository;
        this.orderPersistenceService = orderPersistenceService;
        this.orderRequestMapper = orderRequestMapper;
        this.orderReservationService = orderReservationService;
        this.admissionService = admissionService;
        this.orderDelayQueueRepository = orderDelayQueueRepository;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.admissionTimer = Timer.builder("ticket.order.create.admission").register(meterRegistry);
        this.reserveTimer = Timer.builder("ticket.order.create.reserve").register(meterRegistry);
        this.saveTimer = Timer.builder("ticket.order.create.save").register(meterRegistry);
        this.readTimer = Timer.builder("ticket.order.create.read").register(meterRegistry);
    }

    @Override
    public Order create(OrderCreateCommand command) {
        return create(command, OrderAdmissionContext.empty());
    }

    @Override
    public Order create(OrderCreateCommand command, OrderAdmissionContext context) {
        try {
            Order order = submit(normalize(command),
                    context == null ? OrderAdmissionContext.empty() : context);
            orderMetrics.countCreate(order.getFailureCode() == null
                    ? OrderMetrics.RESULT_SUCCESS : createResult(order.getFailureCode()));
            return order;
        } catch (BusinessException e) {
            orderMetrics.countCreate(createResult(e.getCode()));
            throw e;
        } catch (RuntimeException e) {
            orderMetrics.countCreate(OrderMetrics.RESULT_ERROR);
            throw e;
        }
    }

    private Order submit(OrderCreateCommand normalized, OrderAdmissionContext context) {
        String json = encode(normalized);
        String fingerprint = fingerprint(json);

        Long userId = normalized.userId();
        String token = normalized.clientToken();
        // 历史订单可能没有请求记录。新下单由请求表唯一键仲裁，避免每次都先查一次请求表。
        Optional<Order> legacy = time(meterRegistry.timer("ticket.order.create.history"),
                () -> orderRepository.findByClientToken(userId, token));
        if (legacy.isPresent()) {
            Optional<OrderRequest> existing = orderRequestMapper.findByToken(userId, token);
            if (existing.isPresent() && !fingerprint.equals(existing.get().getFingerprint())) {
                throw new BusinessException(ResultCode.CONFLICT, "同一 clientToken 不能用于不同的下单参数");
            }
            return legacy.get();
        }
        boolean occupied = seatHold.occupied(normalized);
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS);
        OrderRequest request = OrderRequest.builder().
                orderNumber(SnowflakeIdGenerator.getInstance().nextOrderNumber(userId)).
                userId(userId).
                clientToken(token).
                fingerprint(fingerprint).
                commandJson(json).
                state(occupied ? OrderRequest.FAILED : OrderRequest.ADMITTING).
                failureCode(occupied ? ResultCode.CONFLICT.getCode() : null).
                nextAttemptAt(occupied ? now : now.plusSeconds(CLAIM_SECONDS)).
                deadlineAt(now.plusMinutes(5)).
                build();
        try {
            time(meterRegistry.timer("ticket.order.create.register"), () -> orderRequestMapper.insert(request));
        } catch (DuplicateKeyException e) {
            OrderRequest winner = orderRequestMapper.findByToken(userId, token).orElseThrow(() -> e);
            return replay(winner, normalized, fingerprint, context);
        }
        // 同 token 重试由唯一键和 replay 优先裁决，只有新登记的请求才采用预检查结果。
        if (occupied) {
            throw new BusinessException(ResultCode.CONFLICT, "所选座位正在被其他用户预占，请稍后重新选座");
        }
        return admitAndCreate(request, normalized, context);
    }

    private Order replay(OrderRequest request, OrderCreateCommand command, String fingerprint,
                         OrderAdmissionContext context) {
        if (!fingerprint.equals(request.getFingerprint())) {
            throw new BusinessException(ResultCode.CONFLICT, "同一 clientToken 不能用于不同的下单参数");
        }
        String state = request.getState();
        if (OrderRequest.FAILED.equals(state)) {
            return OrderAssembler.pendingOrder(request);
        }
        if (OrderRequest.REQUESTED.equals(state)) {
            return finishCreation(request, command, Attempt.EXISTING_REQUEST, List.of());
        }
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS);
        boolean challenge = OrderRequest.CHALLENGED.equals(state);
        boolean expiredLease = OrderRequest.ADMITTING.equals(state)
                && (request.getFailureCode() != null || !request.getNextAttemptAt().isAfter(now));
        if (!challenge && !expiredLease) {
            return readCreated(request);
        }
        if (!request.getDeadlineAt().isAfter(now)) {
            expireAdmission(request);
            return readLatest(request);
        }
        if (challenge && (context.captchaId() == null || context.captchaCode() == null)) {
            throw new BusinessException(ResultCode.TICKET_RISK_CHALLENGE_REQUIRED);
        }
        LocalDateTime next = now.plusSeconds(CLAIM_SECONDS);
        if (orderRequestMapper.transitionClaimed(request, OrderRequest.ADMITTING, null, next) == 0) {
            return readLatest(request);
        }
        request.setState(OrderRequest.ADMITTING);
        request.setNextAttemptAt(next);
        if (expiredLease && admissionService.hasReservation(request.getOrderNumber())) {
            return finishCreation(request, command, Attempt.LEASE_HELD, List.of());
        }
        return admitAndCreate(request, command, context);
    }

    private Order admitAndCreate(OrderRequest request, OrderCreateCommand command, OrderAdmissionContext context) {
        List<TicketUserDTO> users;
        try {
            users = time(admissionTimer, () -> admissionService.admit(request.getOrderNumber(), command, context));
        } catch (BusinessException e) {
            int code = e.getCode();
            if (code == ResultCode.TICKET_RISK_CHALLENGE_REQUIRED.getCode()
                    || code == ResultCode.CAPTCHA_ERROR.getCode()) {
                orderRequestMapper.transitionClaimed(request, OrderRequest.CHALLENGED, code, request.getDeadlineAt());
            } else if (isRetryable(code)) {
                orderRequestMapper.transitionClaimed(request, OrderRequest.ADMITTING, null, LocalDateTime.now());
            } else {
                orderRequestMapper.transitionClaimed(request, OrderRequest.FAILED, code, LocalDateTime.now());
            }
            throw e;
        } catch (RuntimeException e) {
            // 准入结果未知时交给同 token 重试或占位核对，不直接推进库存。
            orderRequestMapper.transitionClaimed(request, OrderRequest.ADMITTING, null, LocalDateTime.now());
            throw e;
        }
        // 准入占位已在票务库提交。正常路径直接在落单事务中确认租约，省去一次独立提交。
        return finishCreation(request, command, Attempt.LEASE_HELD, users);
    }

    private Order readLatest(OrderRequest request) {
        return readCreated(orderRequestMapper.findByNumber(request.getOrderNumber()).orElseThrow());
    }

    private Order finishCreation(OrderRequest request, OrderCreateCommand command, Attempt attempt,
                                 List<TicketUserDTO> users) {
        Optional<Order> completed = advanceRequest(request, command, attempt, users);
        if (completed.isPresent()) {
            return completed.get();
        }
        return time(readTimer, () -> readLatest(request));
    }

    /** 并发请求可能尚未提交，查不到订单时让客户端继续轮询。 */
    private Order readCreated(OrderRequest request) {
        return orderRepository.findByOrderNumber(request.getOrderNumber()).orElseGet(() -> OrderAssembler.pendingOrder(request));
    }

    @Scheduled(fixedDelayString = "${ticket.order.request-retry-interval-ms:1000}")
    @Override
    public void retryRequests() {
        LocalDateTime now = LocalDateTime.now();
        retryDueRequests(OrderRequest.ADMITTING, now, this::recoverAdmission);
        retryDueRequests(OrderRequest.CHALLENGED, now, this::expireAdmission);
        retryDueRequests(OrderRequest.REQUESTED, now,
                request -> advanceRequest(request, decode(request), Attempt.RETRY, List.of()));
        retryDueRequests(OrderRequest.COMPENSATING, now, this::compensate);
    }

    private void recoverAdmission(OrderRequest request) {
        LocalDateTime now = LocalDateTime.now();
        if (!request.getDeadlineAt().isAfter(now)) {
            expireAdmission(request);
            return;
        }
        // 没有占位时缺少原请求的 IP 和验证码，只允许用户重新提交。
        if (admissionService.hasReservation(request.getOrderNumber())) {
            orderRequestMapper.transitionClaimed(request, OrderRequest.REQUESTED, null, now);
        } else {
            orderRequestMapper.transitionClaimed(request, OrderRequest.ADMITTING,
                    ResultCode.SERVICE_UNAVAILABLE.getCode(), now.plusSeconds(5));
        }
    }

    private void expireAdmission(OrderRequest request) {
        // 占位存在时可能已经扣库存，必须沿用原订单号走库存和额度双重补偿。
        if (OrderRequest.ADMITTING.equals(request.getState())
                && admissionService.hasReservation(request.getOrderNumber())) {
            startCompensation(request, ResultCode.SERVICE_UNAVAILABLE.getCode(), LocalDateTime.now());
            return;
        }
        orderRequestMapper.transitionClaimed(request, OrderRequest.FAILED,
                ResultCode.SERVICE_UNAVAILABLE.getCode(), LocalDateTime.now());
    }

    private void retryDueRequests(String state, LocalDateTime now, Consumer<OrderRequest> retry) {
        for (OrderRequest request : orderRequestMapper.findDue(state, now, REQUEST_BATCH_SIZE)) {
            executeRetry(request, state, retry);
        }
    }

    private void executeRetry(OrderRequest request, String state, Consumer<OrderRequest> retry) {
        try {
            retry.accept(request);
        } catch (RuntimeException e) {
            // 认领时已持久化下一次执行时间，单笔失败由后续调度重试。
            log.warn("下单任务执行失败，等待重试 orderNumber={} state={}", request.getOrderNumber(), state, e);
        }
    }

    private Optional<Order> advanceRequest(OrderRequest request, OrderCreateCommand command,
                                           Attempt attempt, List<TicketUserDTO> users) {
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS);
        String number = request.getOrderNumber();
        if (attempt != Attempt.LEASE_HELD) {
            LocalDateTime lease = now.plusSeconds(CLAIM_SECONDS);
            if (orderRequestMapper.claim(number, OrderRequest.REQUESTED, now, lease) == 0) {
                return Optional.empty();
            }
            request.setNextAttemptAt(lease);
        }
        if (!request.getDeadlineAt().isAfter(now)) {
            startCompensation(request, ResultCode.SERVICE_UNAVAILABLE.getCode(), now);
            return Optional.empty();
        }
        Optional<Order> reserved = reserveTicket(request, command, attempt, users);
        if (reserved.isEmpty()) {
            return Optional.empty();
        }
        // 请求与订单同分片，额度和库存按订单号独立补偿。
        Optional<Order> completed = time(saveTimer, () -> orderPersistenceService.completeLocal(request, reserved.get()));
        completed.ifPresent(this::scheduleLocalTimeout);
        return completed;
    }

    private Optional<Order> reserveTicket(OrderRequest request, OrderCreateCommand command,
                                          Attempt attempt, List<TicketUserDTO> users) {
        String number = request.getOrderNumber();
        try {
            List<TicketUserDTO> buyers = users.isEmpty() ? admissionService.reloadAdmittedBuyers(number, command) : users;
            Order order = time(reserveTimer, () -> orderReservationService.reserve(number, command, buyers));
            return Optional.of(order);
        } catch (BusinessException e) {
            if (isRetryable(e.getCode())) {
                throw e;
            }
            request.setFailureCode(e.getCode());
            if (!startCompensation(request, e.getCode(), LocalDateTime.now())) {
                return Optional.empty();
            }
            if (attempt == Attempt.RETRY) {
                return Optional.empty();
            }
            // 交互式下单失败立即释放额度和已预留库存，避免用户立即重试时被上一笔失败请求的额度占位拒绝。
            compensateAfterReserveFailure(request, number);
            throw e;
        }
    }

    private void compensateAfterReserveFailure(OrderRequest request, String number) {
        try {
            compensate(request);
        } catch (RuntimeException compensationFailure) {
            log.warn("下单失败后的即时补偿未完成，等待补偿任务重试 orderNumber={}", number, compensationFailure);
        }
    }

    /** 超时关单另有数据库到期扫描兜底；这里只负责把订单号放进 Redis 延迟队列。 */
    private void scheduleLocalTimeout(Order order) {
        try {
            orderDelayQueueRepository.schedule(order.getOrderNumber(),
                    Math.max(0, Duration.between(LocalDateTime.now(), order.getExpireAt()).toSeconds()));
        } catch (RuntimeException e) {
            log.debug("无法写入超时队列，数据库仍会关单 orderNumber={}", order.getOrderNumber(), e);
        }
    }

    private boolean isRetryable(int code) {
        return code >= ResultCode.BUSINESS_ERROR.getCode()
                || code == ResultCode.TOO_MANY_REQUESTS.getCode()
                || code == ResultCode.REPEAT_SUBMIT.getCode();
    }

    private boolean startCompensation(OrderRequest request, int failureCode, LocalDateTime now) {
        return orderRequestMapper.transitionClaimed(request, OrderRequest.COMPENSATING, failureCode, now) == 1;
    }

    private void compensate(OrderRequest request) {
        LocalDateTime now = LocalDateTime.now();
        String number = request.getOrderNumber();
        if (orderRequestMapper.claim(number, OrderRequest.COMPENSATING, now, now.plusSeconds(15)) == 0) {
            return;
        }
        orderReservationService.release(number, decode(request));
        orderRequestMapper.transition(number, OrderRequest.COMPENSATING, OrderRequest.FAILED, request.getFailureCode(), LocalDateTime.now());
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

    private <T> T time(Timer timer, Supplier<T> action) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            return action.get();
        } finally {
            sample.stop(timer);
        }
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
        seatMode.validateSelection(seats, command.quantity());
        Long userId = command.userId() == null ? UserContext.requireUserId() : command.userId();
        return new OrderCreateCommand(userId, command.programId(), command.categoryId(), command.quantity(),
                List.copyOf(command.ticketUserIds()), command.clientToken().trim(), List.copyOf(seats),
                seatMode.name(), command.showTimeId());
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
}
