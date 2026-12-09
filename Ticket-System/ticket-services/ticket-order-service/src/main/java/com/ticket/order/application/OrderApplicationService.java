package com.ticket.order.application;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.redis.lock.DistributedLock;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.application.support.OrderStockReleaser;
import com.ticket.order.application.support.RemoteResults;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.repository.OrderDelayQueueRepository;
import com.ticket.order.domain.repository.OrderIdempotencyRepository;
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

/**
 * 下单与订单状态变更的应用服务。
 * 事务只包住落库，Redis / Feign 都在事务外，避免长事务；
 * 扣库存成功但落库失败时同步释放库存补偿。
 */
@Service
public class OrderApplicationService {

    private static final Logger log = LoggerFactory.getLogger(OrderApplicationService.class);

    private final OrderRepository orderRepository;
    private final OrderPersistenceService orderPersistenceService;
    private final OrderIdempotencyRepository idempotencyRepository;
    private final OrderDelayQueueRepository delayQueueRepository;
    private final OrderStockReleaser stockReleaser;
    private final UserClient userClient;
    private final ProgramClient programClient;
    private final PayClient payClient;
    private final OrderOutboxService outboxService;
    private final OrderMetrics orderMetrics;
    private final long timeoutMinutes;
    private final boolean asyncEnabled;
    private final long asyncConfirmTimeoutMs;

    public OrderApplicationService(OrderRepository orderRepository,
                                   OrderPersistenceService orderPersistenceService,
                                   OrderIdempotencyRepository idempotencyRepository,
                                   OrderDelayQueueRepository delayQueueRepository,
                                   OrderStockReleaser stockReleaser,
                                   UserClient userClient,
                                   ProgramClient programClient,
                                   PayClient payClient,
                                   OrderOutboxService outboxService,
                                   OrderMetrics orderMetrics,
                                   @Value("${ticket.order.timeout-minutes:10}") long timeoutMinutes,
                                   @Value("${ticket.order.async.enabled:true}") boolean asyncEnabled,
                                   @Value("${ticket.order.async.confirm-timeout-ms:200}") long asyncConfirmTimeoutMs) {
        this.orderRepository = orderRepository;
        this.orderPersistenceService = orderPersistenceService;
        this.idempotencyRepository = idempotencyRepository;
        this.delayQueueRepository = delayQueueRepository;
        this.stockReleaser = stockReleaser;
        this.userClient = userClient;
        this.programClient = programClient;
        this.payClient = payClient;
        this.outboxService = outboxService;
        this.orderMetrics = orderMetrics;
        this.timeoutMinutes = timeoutMinutes;
        this.asyncEnabled = asyncEnabled;
        this.asyncConfirmTimeoutMs = asyncConfirmTimeoutMs;
    }

    /**
     * 创建订单。
     * 幂等三层：Redis SETNX → d_order.client_token 唯一索引 → 重复请求返回已有订单。
     * 同一用户对同一节目的并发下单在本地锁 + Redis 分布式锁内串行，避免重复扣库存与超卖补偿。
     * <p>
     * 指标计数只包在这一层：业务主体原样放在 {@link #doCreate}，异常仍按原类型抛出，
     * 这样既能把 success / stock_short / duplicate / status_invalid / error 分类统计，
     * 又不会把指标代码掺进幂等、补偿等核心逻辑。
     * </p>
     */
    @DistributedLock(key = "'order:create:' + #command.userId() + ':' + #command.programId()",
            leaseMillis = 10_000, waitMillis = 5_000)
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
        validate(command);
        SeatMode seatMode = parseSeatMode(command.seatMode());
        validateSeatSelection(command, seatMode);
        Long userId = resolveUserId(command);
        String clientToken = command.clientToken().trim();

        if (!idempotencyRepository.tryAcquire(clientToken)) {
            Order existing = orderRepository.findByClientToken(userId, clientToken);
            if (existing != null) {
                return existing;
            }
            throw new BusinessException(ResultCode.REPEAT_SUBMIT, "同一请求正在处理中，请勿重复提交");
        }

        try {
            // Redis 键可能已过期但订单已存在，仍要返回原订单，否则前端重试会重复下单
            Order existing = orderRepository.findByClientToken(userId, clientToken);
            if (existing != null) {
                return existing;
            }

            List<TicketUserDTO> ticketUsers = loadAndValidateTicketUsers(userId, command.ticketUserIds(), command.quantity());
            String orderNumber = SnowflakeIdGenerator.getInstance().nextOrderNumber(userId);

            ProgramDTO program = RemoteResults.requireSuccess(programClient.getProgram(command.programId()));
            if (program == null) {
                throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "节目不存在或已下架");
            }
            String categoryName = resolveCategoryName(command.programId(), command.categoryId());

            StockDeductResult stock = RemoteResults.requireSuccess(programClient.deductStock(
                    new StockDeductRequest(command.programId(), command.categoryId(), command.quantity(),
                            orderNumber, command.seatNos(), seatMode)));

            Order order = buildOrder(command, userId, orderNumber, program, categoryName, stock, ticketUsers);
            return persist(order, command, userId, clientToken);
        } catch (BusinessException e) {
            // 业务失败允许前端用同一个 clientToken 重试
            idempotencyRepository.release(clientToken);
            throw e;
        } catch (RuntimeException e) {
            idempotencyRepository.release(clientToken);
            throw e;
        }
    }

    /**
     * V4：优先走 Kafka 异步落单；事件先写入发件箱再投递，投递失败降级同步落库。
     * <p>
     * 发件箱保证「扣库存成功」之后一定有一条持久化记录可以重投或判死补偿，
     * 不会出现「消息丢了、库存一直占着、用户永远查不到订单」的空窗。
     */
    private Order persist(Order order, OrderCreateCommand command, Long userId, String clientToken) {
        String orderNumber = order.getOrderNumber();
        if (!asyncEnabled) {
            return persistSynchronously(order, command, userId, clientToken);
        }
        boolean published = outboxService.recordAndPublish(OrderCreateEvent.from(order, command));
        if (!published) {
            // 事件已落发件箱但投递失败：先按同步落库保住订单，再把发件箱事件收口为已消费，避免后续重复重投
            log.warn("下单事件投递失败，降级同步落库 orderNumber={}", orderNumber);
            try {
                Order persisted = persistSynchronously(order, command, userId, clientToken);
                outboxService.markConsumed(orderNumber);
                return persisted;
            } catch (RuntimeException e) {
                // 同步落库也失败：库存已由 persistSynchronously 回滚，这里关掉重投防止事件复活
                outboxService.markDeadWithoutCompensation(orderNumber, "异步投递与同步降级均失败");
                throw e;
            }
        }

        // 只等 broker ack，不等落库；这里最多等 confirmTimeoutMs 做一次「读己之写」的尽力确认
        Order confirmed = awaitPersisted(orderNumber, asyncConfirmTimeoutMs);
        if (confirmed != null) {
            log.info("异步落单已被消费方确认 orderNumber={}", orderNumber);
            return confirmed;
        }
        order.setPending(true);
        log.info("下单事件已投递，落库由消费方异步完成 orderNumber={} userId={}", orderNumber, userId);
        return order;
    }

    /** 同步落库：唯一索引冲突 / 落库异常都要回滚库存，成功后写超时关单队列 */
    private Order persistSynchronously(Order order, OrderCreateCommand command, Long userId, String clientToken) {
        String orderNumber = order.getOrderNumber();
        try {
            orderPersistenceService.save(order);
        } catch (DuplicateKeyException e) {
            // 并发相同 clientToken 的另一个请求已落库，释放本次多扣的库存后返回已有订单
            stockReleaser.release(command.programId(), command.categoryId(), command.quantity(), orderNumber, "重复下单补偿");
            Order duplicated = orderRepository.findByClientToken(userId, clientToken);
            if (duplicated != null) {
                return duplicated;
            }
            throw new BusinessException(ResultCode.REPEAT_SUBMIT, "订单已存在，请勿重复提交");
        } catch (RuntimeException e) {
            stockReleaser.release(command.programId(), command.categoryId(), command.quantity(), orderNumber, "落库失败补偿");
            throw e;
        }
        delayQueueRepository.schedule(orderNumber, timeoutMinutes * 60L);
        return order;
    }

    /** 轮询等待消费方落库；不等待时宁可返回 pending，也不阻塞请求线程 */
    private Order awaitPersisted(String orderNumber, long timeoutMs) {
        if (timeoutMs <= 0) {
            return null;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        do {
            Order persisted = orderRepository.findByOrderNumber(orderNumber);
            if (persisted != null) {
                return persisted;
            }
            try {
                Thread.sleep(25L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        } while (System.currentTimeMillis() < deadline);
        return null;
    }

    /** 用户取消订单：只能取消自己的待支付订单；按订单号加锁，避免与支付回调/超时关单交叉写 */
    @DistributedLock(key = "'order:op:' + #orderNumber", leaseMillis = 5_000, waitMillis = 2_000)
    public void cancel(String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = orderRepository.findByOrderNumber(orderNumber);
        if (order == null) {
            throw new BusinessException(ResultCode.ORDER_NOT_FOUND, "订单不存在");
        }
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的订单");
        }
        LocalDateTime now = LocalDateTime.now();
        order.cancel(now);
        if (!orderRepository.cancel(orderNumber, now)) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化，请刷新后重试");
        }
        stockReleaser.release(order, "用户取消");
        delayQueueRepository.remove(orderNumber);
    }

    /** 支付成功回调：CAS 1→3；已取消的订单抛 ORDER_STATUS_INVALID 让支付服务走退款 */
    public void markPaid(String orderNumber, LocalDateTime payTime) {
        Order order = requireOrder(orderNumber);
        if (order.isPaid()) {
            // 上一次可能已支付但座位确认失败，这里幂等重试一次，避免座位长期停留在“锁定”
            confirmSeatsQuietly(orderNumber);
            return;
        }
        LocalDateTime actualPayTime = payTime == null ? LocalDateTime.now() : payTime;
        order.pay(actualPayTime);
        if (!orderRepository.markPaid(orderNumber, actualPayTime)) {
            Order latest = orderRepository.findByOrderNumber(orderNumber);
            if (latest != null && latest.isPaid()) {
                confirmSeatsQuietly(orderNumber);
                return;
            }
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化，忽略本次支付回调");
        }
        // 订单已支付：把锁定座位迁移为已售；失败只记录日志，订单状态不回滚（座位由对账任务兜底）
        confirmSeatsQuietly(orderNumber);
    }

    private void confirmSeatsQuietly(String orderNumber) {
        try {
            programClient.confirmSeats(new SeatConfirmRequest(orderNumber));
        } catch (RuntimeException e) {
            log.error("确认座位失败，等待对账任务兜底 orderNumber={}", orderNumber, e);
        }
    }

    /** 退款回调：CAS 3→4 后释放库存 */
    public void markRefunded(String orderNumber) {
        Order order = requireOrder(orderNumber);
        if (order.isRefunded()) {
            stockReleaser.release(order, "退款重复回调");
            return;
        }
        order.refund();
        if (!orderRepository.markRefunded(orderNumber)) {
            Order latest = orderRepository.findByOrderNumber(orderNumber);
            if (latest != null && latest.isRefunded()) {
                stockReleaser.release(latest, "退款重复回调");
                return;
            }
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单状态已变化，无法退款");
        }
        stockReleaser.release(order, "用户退款");
    }

    /** 创建支付单（支付服务按 orderNumber 幂等，重复调用返回同一张支付单） */
    public PayBillDTO createPayment(String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = requireOrder(orderNumber);
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的订单");
        }
        if (order.getStatus() != OrderStatus.NO_PAY) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "只有待支付订单可以发起支付");
        }
        String subject = order.getProgramTitle() == null || order.getProgramTitle().isBlank()
                ? "票务订单" : order.getProgramTitle();
        return RemoteResults.requireSuccess(payClient.createPayment(
                new PayCreateCommand(orderNumber, userId, order.getTotalAmount(), subject)));
    }

    private Order requireOrder(String orderNumber) {
        Order order = orderRepository.findByOrderNumber(orderNumber);
        if (order == null) {
            throw new BusinessException(ResultCode.ORDER_NOT_FOUND, "订单不存在");
        }
        return order;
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

    private void validate(OrderCreateCommand command) {
        if (command == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "下单参数不能为空");
        }
        if (command.programId() == null || command.categoryId() == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "节目ID与票档ID不能为空");
        }
        if (command.quantity() == null || command.quantity() < 1 || command.quantity() > 6) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票数量必须在 1~6 之间");
        }
        if (command.ticketUserIds() == null || command.ticketUserIds().size() != command.quantity()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人数量必须与购票数量一致");
        }
        if (new HashSet<>(command.ticketUserIds()).size() != command.ticketUserIds().size()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人不能重复");
        }
        if (command.clientToken() == null || command.clientToken().isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "clientToken 不能为空");
        }
        if (command.clientToken().trim().length() > 64) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "clientToken 长度不能超过 64");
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

    private String resolveCategoryName(Long programId, Long categoryId) {
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(programClient.listCategories(programId));
        if (categories == null) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在");
        }
        return categories.stream()
                .filter(category -> categoryId.equals(category.id()))
                .findFirst()
                .map(TicketCategoryDTO::name)
                .orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在"));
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
        order.setShowTime(program.showTime());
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
