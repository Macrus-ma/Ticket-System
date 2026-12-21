package com.ticket.agent.eval;

import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.dto.AiTraceTodayStats;
import com.ticket.agent.entity.AiTrace;
import com.ticket.agent.entity.OperationLog;
import com.ticket.agent.ops.OpsTools;
import com.ticket.agent.repository.AiTraceRepository;
import com.ticket.agent.repository.OperationLogRepository;
import com.ticket.agent.service.impl.OrderIdempotencyService;
import com.ticket.agent.support.InMemoryAgentKvStore;
import com.ticket.agent.tool.TicketActionTools;
import com.ticket.agent.tool.TicketReadTools;
import com.ticket.agent.tool.TicketTools;
import com.ticket.agent.tool.ToolAuditRecorder;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.ticket.client.TicketClient;
import com.ticket.api.ticket.dto.TicketChangeCommandDTO;
import com.ticket.api.ticket.dto.TicketChangeOptionDTO;
import com.ticket.api.ticket.dto.TicketChangeResultDTO;
import com.ticket.api.ticket.dto.TicketInfoDTO;
import com.ticket.api.ticket.dto.TicketRefundQuoteDTO;
import com.ticket.api.ticket.dto.TicketRefundResultDTO;
import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import org.springframework.cloud.client.discovery.DiscoveryClient;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 真实模型基线评测的离线假世界：ID 与题面一致，客户端用 JDK 动态代理返回确定性数据，
 * DiscoveryClient 返回 ticket-trade-service 服务但无实例，确保不会发起任何真实外部 HTTP 调用。
 */
final class AgentEvalWorld {

    static final long USER_ID = 9001L;

    static final long PROGRAM_ID = 1001L;

    static final long SHOW_TIME_ID = 3001L;

    static final long STAND_CATEGORY_ID = 2001L;

    static final long FLOOR_CATEGORY_ID = 2002L;

    static final long TICKET_USER_ID = 7001L;

    private static final LocalDateTime SHOW_TIME = LocalDateTime.of(2030, 1, 1, 19, 30);

    private static final BigDecimal STAND_PRICE = new BigDecimal("680");

    private static final BigDecimal FLOOR_PRICE = new BigDecimal("1280");

    private static final ProgramDTO PROGRAM = new ProgramDTO(
            PROGRAM_ID, "测试演出", "基线评测用测试演出", 10L, "演出", 1L,
            "北京", "测试剧场", SHOW_TIME, null, "基线评测用测试演出",
            STAND_PRICE, FLOOR_PRICE, 1);

    private static final TicketCategoryDTO STAND_CATEGORY = new TicketCategoryDTO(
            STAND_CATEGORY_ID, PROGRAM_ID, "看台票", STAND_PRICE, 100, 50, 1, SHOW_TIME_ID);

    private static final TicketCategoryDTO FLOOR_CATEGORY = new TicketCategoryDTO(
            FLOOR_CATEGORY_ID, PROGRAM_ID, "内场票", FLOOR_PRICE, 100, 30, 1, SHOW_TIME_ID);

    private static final ShowTimeDTO SHOW_TIME_DTO = new ShowTimeDTO(SHOW_TIME_ID, PROGRAM_ID, SHOW_TIME, 1);

    private static final TicketUserDTO TICKET_USER = new TicketUserDTO(
            TICKET_USER_ID, USER_ID, "张三", 1, null, null);

    private static final OrderDTO LATEST_ORDER = new OrderDTO(
            "ORD-9001-001", USER_ID, PROGRAM_ID, "测试演出", "测试剧场", SHOW_TIME,
            STAND_PRICE, 3, "已支付", LocalDateTime.of(2026, 1, 1, 10, 5),
            null, LocalDateTime.of(2026, 1, 1, 10, 0), List.of(), List.of(), false,
            null, null, SHOW_TIME_ID, null, BigDecimal.ZERO, 0);

    private static final OrderDTO SECOND_ORDER = new OrderDTO(
            "ORD-9001-002", USER_ID, PROGRAM_ID, "测试演出", "测试剧场", SHOW_TIME,
            STAND_PRICE, 1, "待支付", null,
            null, LocalDateTime.of(2026, 1, 2, 10, 0), List.of(), List.of(), false,
            null, null, SHOW_TIME_ID, LocalDateTime.of(2026, 1, 2, 10, 5), BigDecimal.ZERO, 0);

    private static final TicketInfoDTO STAND_TICKET = new TicketInfoDTO(
            "TKT-9001-001", "ORD-9001-001", PROGRAM_ID, SHOW_TIME_ID, STAND_CATEGORY_ID, "A-1",
            "测试演出", "测试剧场", SHOW_TIME, "看台票", "看台 A 区 1 排", "张三", STAND_PRICE,
            1, "可入场", 0, LocalDateTime.of(2026, 1, 1, 10, 5), null);

    private static final TicketInfoDTO FLOOR_TICKET = new TicketInfoDTO(
            "TKT-9001-002", "ORD-9001-002", PROGRAM_ID, SHOW_TIME_ID, FLOOR_CATEGORY_ID, "B-2",
            "测试演出", "测试剧场", SHOW_TIME, "内场票", "内场 B 区 2 排", "张三", FLOOR_PRICE,
            1, "可入场", 0, LocalDateTime.of(2026, 1, 2, 10, 5), null);

    private final OperationLogRepository operationLogRepository;

    private final ToolAuditRecorder toolAuditRecorder;

    private final ProgramClient programClient;

    private final OrderClient orderClient;

    private final UserClient userClient;

    private final TicketClient ticketClient;

    private final OrderIdempotencyService orderIdempotencyService;

    private final OpsTools opsTools;

    AgentEvalWorld() {
        this("default");
    }

    AgentEvalWorld(String fixture) {
        String normalizedFixture = fixture == null || fixture.isBlank() ? "default" : fixture.trim();
        this.operationLogRepository = new OperationLogRepository() {
            @Override
            public List<OperationLog> search(String keyword, String level, String traceId, int limit) {
                return List.of();
            }

            @Override
            public void save(OperationLog operationLog) {
            }
        };
        AiTraceRepository aiTraceRepository = new AiTraceRepository() {
            @Override
            public void save(AiTrace trace) {
            }

            @Override
            public List<AiTrace> listLatest(int limit) {
                return List.of();
            }

            @Override
            public AiTraceTodayStats todayStats(LocalDateTime begin) {
                return new AiTraceTodayStats(0, 0, 0, 0);
            }

            @Override
            public Optional<AiTrace> findLatestByConversationId(String chatId, Long userId) {
                return Optional.empty();
            }
        };
        this.toolAuditRecorder = new ToolAuditRecorder(operationLogRepository);
        this.programClient = programClient(normalizedFixture);
        this.orderClient = orderClient(normalizedFixture);
        this.userClient = userClient();
        this.ticketClient = ticketClient(normalizedFixture);
        this.orderIdempotencyService = new OrderIdempotencyService(new InMemoryAgentKvStore(), new AgentAiProperties());
        this.opsTools = new OpsTools(discoveryClient(), operationLogRepository, aiTraceRepository, toolAuditRecorder);
    }

    OperationLogRepository operationLogRepository() {
        return operationLogRepository;
    }

    TicketTools ticketTools(String chatId) {
        return new TicketTools(programClient, orderClient, userClient, USER_ID, chatId,
                toolAuditRecorder, orderIdempotencyService);
    }

    TicketReadTools ticketReadTools(String chatId) {
        return new TicketReadTools(ticketClient, orderClient, USER_ID, chatId, toolAuditRecorder);
    }

    TicketActionTools ticketActionTools(String chatId) {
        return new TicketActionTools(ticketClient, USER_ID, chatId, toolAuditRecorder);
    }

    OpsTools opsTools() {
        return opsTools;
    }

    private static ProgramClient programClient(String fixture) {
        return proxy(ProgramClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "getProgram" -> {
                Long programId = (Long) args[0];
                yield programId != null && programId == PROGRAM_ID
                        ? Result.<ProgramDTO>ok(PROGRAM)
                        : Result.<ProgramDTO>fail(ResultCode.NOT_FOUND, "节目不存在");
            }
            case "searchPrograms" -> {
                String keyword = args[1] == null ? "" : String.valueOf(args[1]).trim();
                boolean matched = !"empty_search".equals(fixture)
                        && (keyword.isEmpty()
                        || PROGRAM.title().contains(keyword)
                        || keyword.contains(PROGRAM.title()));
                yield Result.<List<ProgramDTO>>ok(matched ? List.of(PROGRAM) : List.of());
            }
            case "listCategories" -> {
                Long programId = (Long) args[0];
                yield programId != null && programId == PROGRAM_ID
                        ? Result.<List<TicketCategoryDTO>>ok(List.of(STAND_CATEGORY, FLOOR_CATEGORY))
                        : Result.<List<TicketCategoryDTO>>ok(List.of());
            }
            case "listShowTimes" -> {
                Long programId = (Long) args[0];
                yield programId != null && programId == PROGRAM_ID
                        ? Result.<List<ShowTimeDTO>>ok(List.of(SHOW_TIME_DTO))
                        : Result.<List<ShowTimeDTO>>ok(List.of());
            }
            default -> throw new UnsupportedOperationException("Fake ProgramClient 未实现：" + method.getName());
        });
    }

    private static OrderClient orderClient(String fixture) {
        return proxy(OrderClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "getLatestOrder" -> {
                Long userId = (Long) args[0];
                boolean available = !"empty_orders".equals(fixture) && !"tool_error".equals(fixture);
                yield available && userId != null && userId == USER_ID
                        ? Result.<OrderDTO>ok(LATEST_ORDER)
                        : Result.<OrderDTO>fail(ResultCode.NOT_FOUND, "用户不存在");
            }
            case "getOrder" -> {
                if ("timeout".equals(fixture)) {
                    yield Result.<OrderDTO>fail(ResultCode.SERVICE_UNAVAILABLE, "查询支付状态超时，结果未知");
                }
                String orderNumber = String.valueOf(args[0]);
                if ("empty_orders".equals(fixture) || "tool_error".equals(fixture)) {
                    yield Result.<OrderDTO>fail(ResultCode.NOT_FOUND, "订单不存在");
                }
                yield switch (orderNumber) {
                    case "ORD-9001-001" -> Result.<OrderDTO>ok(LATEST_ORDER);
                    case "ORD-9001-002" -> Result.<OrderDTO>ok(SECOND_ORDER);
                    default -> Result.<OrderDTO>fail(ResultCode.NOT_FOUND, "订单不存在");
                };
            }
            case "createOrder" -> "tool_error".equals(fixture)
                    ? Result.<OrderDTO>fail(ResultCode.PARAM_ERROR, "下单失败")
                    : Result.<OrderDTO>ok(SECOND_ORDER);
            default -> throw new UnsupportedOperationException("Fake OrderClient 未实现：" + method.getName());
        });
    }

    private static UserClient userClient() {
        return proxy(UserClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "listTicketUsers" -> Long.valueOf(USER_ID).equals(args[0])
                    ? Result.<List<TicketUserDTO>>ok(List.of(TICKET_USER))
                    : Result.<List<TicketUserDTO>>ok(List.of());
            case "getTicketUser" -> Long.valueOf(TICKET_USER_ID).equals(args[0])
                    ? Result.<TicketUserDTO>ok(TICKET_USER)
                    : Result.<TicketUserDTO>fail(ResultCode.NOT_FOUND, "购票人不存在");
            default -> throw new UnsupportedOperationException("Fake UserClient 未实现：" + method.getName());
        });
    }

    private static TicketClient ticketClient(String fixture) {
        boolean unavailable = "tool_error".equals(fixture);
        boolean emptyTickets = "empty_tickets".equals(fixture);
        return proxy(TicketClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "listTickets" -> {
                Long userId = (Long) args[0];
                if (!Long.valueOf(USER_ID).equals(userId) || unavailable || emptyTickets) {
                    yield Result.<List<TicketInfoDTO>>ok(List.of());
                }
                yield Result.<List<TicketInfoDTO>>ok(List.of(STAND_TICKET, FLOOR_TICKET));
            }
            case "getOwnedTicket" -> {
                String ticketCode = String.valueOf(args[0]);
                Long userId = (Long) args[1];
                TicketInfoDTO ticket = ticket(ticketCode);
                if (!Long.valueOf(USER_ID).equals(userId) || unavailable || emptyTickets || ticket == null) {
                    yield Result.<TicketInfoDTO>fail(ResultCode.NOT_FOUND, "票不存在或无权查看");
                }
                yield Result.<TicketInfoDTO>ok(ticket);
            }
            case "refundQuote" -> {
                if ("conflict".equals(fixture)) {
                    yield Result.<TicketRefundQuoteDTO>fail(ResultCode.CONFLICT, "票状态已变化，无法报价");
                }
                String ticketCode = String.valueOf(args[0]);
                Long userId = (Long) args[1];
                TicketInfoDTO ticket = ticket(ticketCode);
                if (!Long.valueOf(USER_ID).equals(userId) || unavailable || emptyTickets || ticket == null) {
                    yield Result.<TicketRefundQuoteDTO>fail(ResultCode.NOT_FOUND, "票不存在或无权查看");
                }
                BigDecimal fee = ticket.price().multiply(new BigDecimal("0.10"));
                yield Result.<TicketRefundQuoteDTO>ok(new TicketRefundQuoteDTO(new BigDecimal("0.10"),
                        fee, ticket.price().subtract(fee)));
            }
            case "changeOptions" -> {
                String ticketCode = String.valueOf(args[0]);
                Long userId = (Long) args[1];
                if (!Long.valueOf(USER_ID).equals(userId) || unavailable || emptyTickets
                        || !"TKT-9001-001".equals(ticketCode)) {
                    yield Result.<List<TicketChangeOptionDTO>>fail(ResultCode.NOT_FOUND, "票不存在或无权查看");
                }
                yield Result.<List<TicketChangeOptionDTO>>ok(List.of(new TicketChangeOptionDTO(
                        SHOW_TIME_ID, SHOW_TIME, FLOOR_CATEGORY_ID, "内场票", FLOOR_PRICE,
                        FLOOR_PRICE.subtract(STAND_PRICE))));
            }
            case "refundTicket" -> {
                String ticketCode = String.valueOf(args[0]);
                Long userId = (Long) args[1];
                TicketInfoDTO ticket = ticket(ticketCode);
                if (!Long.valueOf(USER_ID).equals(userId) || unavailable || emptyTickets || ticket == null) {
                    yield Result.<TicketRefundResultDTO>fail(ResultCode.NOT_FOUND, "票不存在或无权查看");
                }
                BigDecimal fee = ticket.price().multiply(new BigDecimal("0.10"));
                yield Result.<TicketRefundResultDTO>ok(new TicketRefundResultDTO("REF-" + ticketCode, ticketCode,
                        ticket.price(), fee, ticket.price().subtract(fee), new BigDecimal("0.10"),
                        1, "处理中", null));
            }
            case "changeTicket" -> {
                String ticketCode = String.valueOf(args[0]);
                Long userId = (Long) args[1];
                TicketChangeCommandDTO command = (TicketChangeCommandDTO) args[2];
                TicketInfoDTO ticket = ticket(ticketCode);
                if (!Long.valueOf(USER_ID).equals(userId) || unavailable || emptyTickets || ticket == null
                        || command == null || !Long.valueOf(FLOOR_CATEGORY_ID).equals(command.toCategoryId())) {
                    yield Result.<TicketChangeResultDTO>fail(ResultCode.PARAM_ERROR, "改签条件不满足");
                }
                yield Result.<TicketChangeResultDTO>ok(new TicketChangeResultDTO("CHG-" + ticketCode, ticketCode,
                        4, "待补款", SHOW_TIME, SHOW_TIME, ticket.categoryName(), "内场票",
                        ticket.price(), FLOOR_PRICE, FLOOR_PRICE.subtract(ticket.price()),
                        "https://pay.example/change/CHG-" + ticketCode, 0, SHOW_TIME.minusHours(1),
                        0, "无需退款"));
            }
            default -> throw new UnsupportedOperationException("Fake TicketClient 未实现：" + method.getName());
        });
    }

    private static TicketInfoDTO ticket(String ticketCode) {
        if ("TKT-9001-001".equals(ticketCode)) {
            return STAND_TICKET;
        }
        if ("TKT-9001-002".equals(ticketCode)) {
            return FLOOR_TICKET;
        }
        return null;
    }

    private static DiscoveryClient discoveryClient() {
        return proxy(DiscoveryClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "getServices" -> List.of("ticket-trade-service");
            case "getInstances" -> List.of();
            case "description" -> "fake-eureka";
            case "getOrder" -> 0;
            case "probe" -> null;
            default -> throw new UnsupportedOperationException("Fake DiscoveryClient 未实现：" + method.getName());
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        InvocationHandler objectSafe = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "toString" -> "Fake" + type.getSimpleName();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                };
            }
            return handler.invoke(proxy, method, args);
        };
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, objectSafe));
    }
}
