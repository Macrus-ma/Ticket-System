package com.ticket.agent.application.eval;

import com.ticket.agent.application.OrderIdempotencyService;
import com.ticket.agent.application.tool.ToolAuditRecorder;
import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;
import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.ops.OpsTools;
import com.ticket.agent.infrastructure.tool.TicketTools;
import com.ticket.agent.support.InMemoryAgentKvStore;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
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
            STAND_PRICE, 2, "已支付", LocalDateTime.of(2026, 1, 1, 10, 5),
            null, LocalDateTime.of(2026, 1, 1, 10, 0), List.of(), List.of(), false,
            null, null, SHOW_TIME_ID, null, BigDecimal.ZERO, 0);

    private static final OrderDTO SECOND_ORDER = new OrderDTO(
            "ORD-9001-002", USER_ID, PROGRAM_ID, "测试演出", "测试剧场", SHOW_TIME,
            STAND_PRICE, 1, "待支付", null,
            null, LocalDateTime.of(2026, 1, 2, 10, 0), List.of(), List.of(), false,
            null, null, SHOW_TIME_ID, LocalDateTime.of(2026, 1, 2, 10, 5), BigDecimal.ZERO, 0);

    private final OperationLogRepository operationLogRepository;

    private final ToolAuditRecorder toolAuditRecorder;

    private final ProgramClient programClient;

    private final OrderClient orderClient;

    private final UserClient userClient;

    private final OrderIdempotencyService orderIdempotencyService;

    private final OpsTools opsTools;

    AgentEvalWorld() {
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
        };
        this.toolAuditRecorder = new ToolAuditRecorder(operationLogRepository);
        this.programClient = programClient();
        this.orderClient = orderClient();
        this.userClient = userClient();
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

    OpsTools opsTools() {
        return opsTools;
    }

    private static ProgramClient programClient() {
        return proxy(ProgramClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "getProgram" -> {
                Long programId = (Long) args[0];
                yield programId != null && programId == PROGRAM_ID
                        ? Result.<ProgramDTO>ok(PROGRAM)
                        : Result.<ProgramDTO>fail(ResultCode.NOT_FOUND, "节目不存在");
            }
            case "searchPrograms" -> {
                String keyword = args[1] == null ? "" : String.valueOf(args[1]).trim();
                boolean matched = keyword.isEmpty()
                        || PROGRAM.title().contains(keyword)
                        || keyword.contains(PROGRAM.title());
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

    private static OrderClient orderClient() {
        return proxy(OrderClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "getLatestOrder" -> {
                Long userId = (Long) args[0];
                yield userId != null && userId == USER_ID
                        ? Result.<OrderDTO>ok(LATEST_ORDER)
                        : Result.<OrderDTO>fail(ResultCode.NOT_FOUND, "用户不存在");
            }
            case "getOrder" -> {
                String orderNumber = String.valueOf(args[0]);
                yield switch (orderNumber) {
                    case "ORD-9001-001" -> Result.<OrderDTO>ok(LATEST_ORDER);
                    case "ORD-9001-002" -> Result.<OrderDTO>ok(SECOND_ORDER);
                    default -> Result.<OrderDTO>fail(ResultCode.NOT_FOUND, "订单不存在");
                };
            }
            case "createOrder" -> Result.<OrderDTO>ok(SECOND_ORDER);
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
