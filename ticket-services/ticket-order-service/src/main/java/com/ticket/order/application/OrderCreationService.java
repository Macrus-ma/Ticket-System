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
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderRequestMapper;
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
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 按用户和幂等键推进下单请求。远程预占和补偿都在数据库事务之外执行。 */
@Service
public class OrderCreationService {

    private static final Logger log = LoggerFactory.getLogger(OrderCreationService.class);
    private static final long CONFIRM_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
    private static final int REQUEST_BATCH_SIZE = 50;

    private final OrderRepository orderRepository;
    private final OrderPersistenceService persistence;
    private final OrderRequestMapper requests;
    private final OrderReservationService reservations;
    private final OrderAdmissionService admissionService;
    private final OrderOutboxService outboxService;
    private final ObjectMapper objectMapper;
    private final long confirmTimeoutMs;

    public OrderCreationService(OrderRepository orderRepository, OrderPersistenceService persistence,
                                OrderRequestMapper requests, OrderReservationService reservations,
                                OrderAdmissionService admissionService, OrderOutboxService outboxService,
                                ObjectMapper objectMapper,
                                @Value("${ticket.order.async.confirm-timeout-ms:200}") long confirmTimeoutMs) {
        this.orderRepository = orderRepository;
        this.persistence = persistence;
        this.requests = requests;
        this.reservations = reservations;
        this.admissionService = admissionService;
        this.outboxService = outboxService;
        this.objectMapper = objectMapper;
        this.confirmTimeoutMs = confirmTimeoutMs;
    }

    public Order create(OrderCreateCommand normalized, OrderAdmissionContext context) {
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
        String orderNumber = SnowflakeIdGenerator.getInstance().nextOrderNumber(userId);
        admissionService.admit(orderNumber, normalized, context);
        OrderRequest request;
        try {
            request = saveRequest(orderNumber, userId, token, json, fingerprint);
        } catch (DuplicateKeyException e) {
            // 同一用户并发提交：另一个请求已抢到该 clientToken，释放本次为孤儿订单号预占的额度
            admissionService.release(orderNumber);
            request = requests.findByToken(userId, token).orElseThrow(() -> e);
        } catch (RuntimeException e) {
            admissionService.release(orderNumber);
            throw e;
        }
        return continueCreation(request, normalized, fingerprint);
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
        request.setNextAttemptAt(now);
        request.setDeadlineAt(now.plusMinutes(5));
        requests.insert(request);
        return request;
    }

    private Order continueCreation(OrderRequest request, OrderCreateCommand command, String fingerprint) {
        if (!fingerprint.equals(request.getFingerprint())) {
            throw new BusinessException(ResultCode.CONFLICT, "同一 clientToken 不能用于不同的下单参数");
        }
        if (OrderRequest.FAILED.equals(request.getState())) {
            return request.pendingOrder();
        }
        if (OrderRequest.REQUESTED.equals(request.getState())) {
            advanceRequest(request, () -> command, true);
        }
        return readCreated(request);
    }

    /**
     * 读己之写：异步落单后最多等 {@code confirm-timeout-ms} 确认落库，查到了返回持久化订单（pending=false），
     * 查不到再返回 pending，客户端自行轮询。配置为 0 时跳过等待。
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
            event = reservations.reserve(number, command.get());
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
}
