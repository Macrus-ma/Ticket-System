package com.ticket.agent.infrastructure.tool;

import com.ticket.agent.application.tool.ToolAuditRecorder;
import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderItemDTO;
import com.ticket.api.order.dto.OrderTicketDTO;
import com.ticket.api.ticket.client.TicketClient;
import com.ticket.api.ticket.dto.TicketChangeOptionDTO;
import com.ticket.api.ticket.dto.TicketInfoDTO;
import com.ticket.api.ticket.dto.TicketRefundQuoteDTO;
import com.ticket.common.core.api.Result;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 统一 AGENT 只读工具的离线测试：验证 userId 绑定、归属校验、格式化与失败文本。
 */
class TicketReadToolsTest {

    private static final Long USER_ID = 9001L;

    @Test
    @DisplayName("票夹、票面、改签选项和退票试算都绑定当前 userId 并返回可读文本")
    void readToolsBindCurrentUserAndFormatResult() {
        List<String> auditTools = new ArrayList<>();
        AtomicLong listUserId = new AtomicLong();
        AtomicLong detailUserId = new AtomicLong();
        AtomicLong quoteUserId = new AtomicLong();
        AtomicLong changeUserId = new AtomicLong();
        TicketClient ticketClient = proxy(TicketClient.class, (method, args) -> switch (method) {
            case "listTickets" -> {
                listUserId.set((Long) args[0]);
                yield Result.ok(List.of(ticketInfo("TKT-9001-001", "ORD-9001-001", "看台票")));
            }
            case "getOwnedTicket" -> {
                detailUserId.set((Long) args[1]);
                yield Result.ok(ticketInfo("TKT-9001-001", "ORD-9001-001", "看台票"));
            }
            case "refundQuote" -> {
                quoteUserId.set((Long) args[1]);
                yield Result.ok(new TicketRefundQuoteDTO(new BigDecimal("0.10"),
                        new BigDecimal("68"), new BigDecimal("612")));
            }
            case "changeOptions" -> {
                changeUserId.set((Long) args[1]);
                yield Result.ok(List.of(new TicketChangeOptionDTO(3001L,
                        LocalDateTime.of(2030, 1, 1, 19, 30), 2002L, "内场票",
                        new BigDecimal("1280"), new BigDecimal("600"))));
            }
            default -> throw new UnsupportedOperationException(method);
        });
        TicketReadTools tools = new TicketReadTools(ticketClient, null, USER_ID, "chat-1",
                auditRecorder(auditTools));

        String tickets = tools.getMyTickets();
        String detail = tools.getTicketDetail("TKT-9001-001");
        String quote = tools.getRefundQuote("TKT-9001-001");
        String options = tools.getChangeOptions("TKT-9001-001");

        assertThat(listUserId).hasValue(USER_ID);
        assertThat(detailUserId).hasValue(USER_ID);
        assertThat(quoteUserId).hasValue(USER_ID);
        assertThat(changeUserId).hasValue(USER_ID);
        assertThat(tickets).contains("TKT-9001-001", "测试演出", "看台票", "可入场");
        assertThat(detail).contains("ORD-9001-001", "测试演出", "680");
        assertThat(quote).contains("10%", "68", "612");
        assertThat(options).contains("内场票", "1280", "600");
        assertThat(auditTools).containsExactly("getMyTickets", "getTicketDetail",
                "getRefundQuote", "getChangeOptions");
    }

    @Test
    @DisplayName("订单详情不能查看其他用户的订单且不泄露订单内容")
    void orderDetailRejectsOtherUsersOrder() {
        OrderDTO otherOrder = order(9002L, "ORD-9002-001", "别人的演出");
        OrderClient orderClient = proxy(OrderClient.class, (method, args) -> {
            if ("getOrder".equals(method)) {
                return Result.ok(otherOrder);
            }
            throw new UnsupportedOperationException(method);
        });
        TicketReadTools tools = new TicketReadTools(null, orderClient, USER_ID, "chat-1",
                auditRecorder(new ArrayList<>()));

        String answer = tools.getOrderDetail("ORD-9002-001");

        assertThat(answer).contains("无权查看");
        assertThat(answer).doesNotContain("ORD-9002-001", "别人的演出", "测试演出");
    }

    @Test
    @DisplayName("远程服务业务失败时返回中文失败提示而不抛异常")
    void remoteBusinessFailureIsReturnedAsText() {
        TicketClient ticketClient = proxy(TicketClient.class, (method, args) -> switch (method) {
            case "getOwnedTicket" -> Result.fail(404, "票不存在");
            case "refundQuote" -> Result.fail(404, "票不存在");
            default -> throw new UnsupportedOperationException(method);
        });
        TicketReadTools tools = new TicketReadTools(ticketClient, null, USER_ID, "chat-1",
                auditRecorder(new ArrayList<>()));

        assertThat(tools.getTicketDetail("TKT-NOT-EXIST")).contains("查询票面详情失败", "票不存在");
        assertThat(tools.getRefundQuote("TKT-NOT-EXIST")).contains("查询退票试算失败", "票不存在");
    }

    private TicketInfoDTO ticketInfo(String ticketCode, String orderNumber, String categoryName) {
        return new TicketInfoDTO(ticketCode, orderNumber, 1001L, 3001L, 2001L, "A-1",
                "测试演出", "测试剧场", LocalDateTime.of(2030, 1, 1, 19, 30), categoryName,
                "看台 A 区 1 排", "张三", new BigDecimal("680"), 1, "可入场", 0,
                LocalDateTime.of(2026, 1, 1, 10, 0), null);
    }

    private OrderDTO order(Long userId, String orderNumber, String programTitle) {
        return new OrderDTO(orderNumber, userId, 1001L, programTitle, "测试剧场",
                LocalDateTime.of(2030, 1, 1, 19, 30), new BigDecimal("680"), 1, "已支付",
                null, null, LocalDateTime.of(2026, 1, 1, 10, 0),
                List.of(new OrderItemDTO(2001L, "看台票", new BigDecimal("680"), 1)),
                List.of(new OrderTicketDTO(7001L, "张三", "110101********1234", "看台 A 区 1 排", "A-1")),
                false, null, null, 3001L, null, BigDecimal.ZERO, 0);
    }

    private ToolAuditRecorder auditRecorder(List<String> toolNames) {
        OperationLogRepository repository = new OperationLogRepository() {
            @Override
            public List<OperationLog> search(String keyword, String level, String traceId, int limit) {
                return List.of();
            }

            @Override
            public void save(OperationLog operationLog) {
                String message = operationLog.message();
                if (message != null) {
                    int start = message.indexOf("tool=");
                    if (start >= 0) {
                        int end = message.indexOf(' ', start);
                        toolNames.add(message.substring(start + 5, end < 0 ? message.length() : end));
                    }
                }
            }
        };
        return new ToolAuditRecorder(repository);
    }

    @SuppressWarnings("unchecked")
    private <T> T proxy(Class<T> type, Invocation invocation) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> type.getSimpleName() + "Proxy";
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    }
                    return invocation.call(method.getName(), args == null ? new Object[0] : args);
                });
    }

    @FunctionalInterface
    private interface Invocation {

        Object call(String method, Object[] args);
    }
}
