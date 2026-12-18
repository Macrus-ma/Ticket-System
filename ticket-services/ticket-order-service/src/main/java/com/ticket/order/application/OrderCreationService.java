package com.ticket.order.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderRequest;
import com.ticket.order.domain.repository.OrderDelayQueueRepository;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderRequestMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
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
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 按用户和幂等键推进下单请求。远程预占和补偿都在数据库事务之外执行。 */
@Service
public class OrderCreationService {

    private static final Logger log = LoggerFactory.getLogger(OrderCreationService.class);
    private static final int REQUEST_BATCH_SIZE = 50;

    private final OrderRepository orderRepository;
    private final OrderPersistenceService persistence;
    private final OrderRequestMapper requests;
    private final OrderReservationService reservations;
    private final OrderAdmissionService admissionService;
    private final OrderOutboxService outboxService;
    private final OrderDelayQueueRepository delayQueue;
    private final OrderCreateWaiter createWaiter;
    private final ObjectMapper objectMapper;
    private final long confirmTimeoutMs;
    private final boolean localComplete;
    private final MeterRegistry meterRegistry;
    private final Timer admissionTimer;
    private final Timer reserveTimer;
    private final Timer prepareTimer;
    private final Timer dispatchTimer;
    private final Timer readTimer;
    private final Timer saveTimer;
    private final Timer localCompleteTimer;

    public OrderCreationService(OrderRepository orderRepository, OrderPersistenceService persistence,
                                OrderRequestMapper requests, OrderReservationService reservations,
                                OrderAdmissionService admissionService, OrderOutboxService outboxService,
                                OrderDelayQueueRepository delayQueue,
                                OrderCreateWaiter createWaiter,
                                ObjectMapper objectMapper,
                                MeterRegistry meterRegistry,
                                @Value("${ticket.order.async.confirm-timeout-ms:200}") long confirmTimeoutMs,
                                @Value("${ticket.order.local-complete-enabled:false}") boolean localComplete) {
        this.orderRepository = orderRepository;
        this.persistence = persistence;
        this.requests = requests;
        this.reservations = reservations;
        this.admissionService = admissionService;
        this.outboxService = outboxService;
        this.delayQueue = delayQueue;
        this.createWaiter = createWaiter;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.confirmTimeoutMs = confirmTimeoutMs;
        this.localComplete = localComplete;
        this.admissionTimer = Timer.builder("ticket.order.create.admission").register(meterRegistry);
        this.reserveTimer = Timer.builder("ticket.order.create.reserve").register(meterRegistry);
        this.prepareTimer = Timer.builder("ticket.order.create.prepare").register(meterRegistry);
        this.dispatchTimer = Timer.builder("ticket.order.create.dispatch").register(meterRegistry);
        this.readTimer = Timer.builder("ticket.order.create.read").register(meterRegistry);
        this.saveTimer = Timer.builder("ticket.order.create.save").register(meterRegistry);
        this.localCompleteTimer = Timer.builder("ticket.order.create.localComplete").register(meterRegistry);
    }

    public Order create(OrderCreateCommand normalized, OrderAdmissionContext context) {
        String json = encode(normalized);
        String fingerprint = fingerprint(json);

        Long userId = normalized.userId();
        String token = normalized.clientToken();
        Optional<OrderRequest> existing = requests.findByToken(userId, token);
        if (existing.isPresent()) {
            return continueCreation(existing.get(), normalized, fingerprint, false);
        }
        Optional<Order> legacy = orderRepository.findByClientToken(userId, token);
        if (legacy.isPresent()) {
            return legacy.get();
        }
        String orderNumber = SnowflakeIdGenerator.getInstance().nextOrderNumber(userId);
        time(admissionTimer, () -> {
            admissionService.admit(orderNumber, normalized, context);
            return null;
        });
        OrderRequest request;
        boolean claimOwned = true;
        try {
            request = time(saveTimer, () -> saveRequest(orderNumber, userId, token, json, fingerprint));
        } catch (DuplicateKeyException e) {
            // 同一用户并发提交：另一个请求已抢到该 clientToken，释放本次为孤儿订单号预占的额度
            admissionService.release(orderNumber);
            request = requests.findByToken(userId, token).orElseThrow(() -> e);
            claimOwned = false;
        } catch (RuntimeException e) {
            admissionService.release(orderNumber);
            throw e;
        }
        return continueCreation(request, normalized, fingerprint, claimOwned);
    }

    private OrderRequest saveRequest(String orderNumber, Long userId, String token, String json, String fingerprint) {
        LocalDateTime now = LocalDateTime.now();
        OrderRequest request = new OrderRequest();
        request.setOrderNumber(orderNumber);
        request.setUserId(userId);
        request.setClientToken(token);
        request.setFingerprint(fingerprint);
        request.setCommandJson(json);
        request.setState(OrderRequest.REQUESTED);
        // 新建请求由当前请求线程直接推进；把下次可认领时间推后，避免重试任务并发抢同一请求。
        request.setNextAttemptAt(now.plusSeconds(30));
        request.setDeadlineAt(now.plusMinutes(5));
        requests.insert(request);
        return request;
    }

    private Order continueCreation(OrderRequest request, OrderCreateCommand command, String fingerprint,
                                   boolean claimOwned) {
        if (!fingerprint.equals(request.getFingerprint())) {
            throw new BusinessException(ResultCode.CONFLICT, "同一 clientToken 不能用于不同的下单参数");
        }
        if (OrderRequest.FAILED.equals(request.getState())) {
            return request.pendingOrder();
        }
        if (OrderRequest.REQUESTED.equals(request.getState())) {
            Optional<Order> completed = advanceRequest(request, () -> command, true, claimOwned);
            if (completed.isPresent()) {
                Order order = completed.get();
                Optional<LocalDateTime> createTime = time(readTimer,
                        () -> orderRepository.findCreateTime(order.getOrderNumber()));
                if (createTime.isPresent()) {
                    order.setCreateTime(createTime.get());
                    return order;
                }
            }
        }
        return time(readTimer, () -> readCreated(request));
    }

    /**
     * 读己之写：异步落单后最多等 {@code confirm-timeout-ms} 确认落库，查到了返回持久化订单（pending=false），
     * 查不到再返回 pending，客户端自行轮询。配置为 0 时跳过等待。
     */
    private Order readCreated(OrderRequest request) {
        if (localComplete || confirmTimeoutMs <= 0) {
            // 本地落单已在请求线程提交，直接读一次即可；不注册等待器，也不做 200ms 兜底等待。
            return orderRepository.findByOrderNumber(request.getOrderNumber()).orElseGet(request::pendingOrder);
        }
        OrderCreateWaiter.Waiter waiter = createWaiter.register(request.getOrderNumber());
        try {
            Optional<Order> persisted = orderRepository.findByOrderNumber(request.getOrderNumber());
            if (persisted.isEmpty()) {
                createWaiter.await(waiter, confirmTimeoutMs);
                persisted = orderRepository.findByOrderNumber(request.getOrderNumber());
            }
            return persisted.orElseGet(request::pendingOrder);
        } finally {
            createWaiter.close(waiter);
        }
    }

    @Scheduled(fixedDelayString = "${ticket.order.request-retry-interval-ms:1000}")
    public void retryRequests() {
        LocalDateTime now = LocalDateTime.now();
        retryDueRequests(OrderRequest.REQUESTED, now,
                request -> {
                    advanceRequest(request, () -> decode(request), false, false);
                });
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

    private Optional<Order> advanceRequest(OrderRequest request, Supplier<OrderCreateCommand> command,
                                           boolean interactive, boolean claimOwned) {
        LocalDateTime now = LocalDateTime.now();
        String number = request.getOrderNumber();
        if (!claimOwned && requests.claim(number, OrderRequest.REQUESTED, now, now.plusSeconds(30)) == 0) {
            return Optional.empty();
        }
        if (!request.getDeadlineAt().isAfter(now)) {
            startCompensation(number, ResultCode.SERVICE_UNAVAILABLE.getCode(), now);
            return Optional.empty();
        }
        OrderCreateEvent event;
        try {
            event = time(reserveTimer, () -> reservations.reserve(number, command.get()));
        } catch (BusinessException e) {
            if (isRetryable(e.getCode())) {
                throw e;
            }
            request.setFailureCode(e.getCode());
            startCompensation(number, e.getCode(), LocalDateTime.now());
            if (interactive) {
                // 交互式下单失败立即释放额度和已预留库存，避免用户立即重试时被上一笔失败请求的额度占位拒绝。
                try {
                    compensate(request);
                } catch (RuntimeException compensationFailure) {
                    log.warn("下单失败后的即时补偿未完成，等待补偿任务重试 orderNumber={}", number, compensationFailure);
                }
                throw e;
            }
            return Optional.empty();
        }
        if (localComplete) {
            Optional<Order> completed = time(localCompleteTimer, () -> persistence.prepareAndCompleteLocal(event));
            completed.ifPresent(this::scheduleLocalTimeout);
            return completed;
        } else if (time(prepareTimer, () -> persistence.prepare(event))) {
            time(dispatchTimer, () -> {
                outboxService.dispatch(event);
                return null;
            });
        }
        return Optional.empty();
    }

    /** 本地落单不再依赖 Kafka 消费者安排超时；Redis 写入失败仍由数据库到期扫描兜底。 */
    private void scheduleLocalTimeout(Order order) {
        try {
            delayQueue.schedule(order.getOrderNumber(),
                    Math.max(0, Duration.between(LocalDateTime.now(), order.getExpireAt()).toSeconds()));
        } catch (RuntimeException e) {
            log.debug("无法写入本地落单超时队列，数据库仍会关单 orderNumber={}", order.getOrderNumber(), e);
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

    private void compensate(OrderRequest request) {
        LocalDateTime now = LocalDateTime.now();
        String number = request.getOrderNumber();
        if (requests.claim(number, OrderRequest.COMPENSATING, now, now.plusSeconds(15)) == 0) {
            return;
        }
        reservations.release(number, decode(request));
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

    private <T> T time(Timer timer, Supplier<T> action) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            return action.get();
        } finally {
            sample.stop(timer);
        }
    }
}
