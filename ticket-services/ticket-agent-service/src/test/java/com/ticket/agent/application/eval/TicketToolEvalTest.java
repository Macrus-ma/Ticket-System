package com.ticket.agent.application.eval;

import com.ticket.agent.domain.tool.TicketTools;
import com.ticket.agent.domain.tool.ToolAuditRecorder;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TicketToolEvalTest {

    @Test
    void identicalPriceBandsRemainDistinguishableByShow() {
        ProgramClient program = client(Result.ok(List.of(
                new TicketCategoryDTO(101L, 7L, "普通票", BigDecimal.TEN, 20, 0, 1, 301L),
                new TicketCategoryDTO(102L, 7L, "普通票", BigDecimal.TEN, 20, 3, 1, 302L))));
        String information = tools(program).listTicketCategories(7L);

        List<String> rows = information.lines().toList();
        assertTrue(rows.get(1).contains("2030-01-01 18:30") && rows.get(1).contains("余票 0")
                && rows.get(1).contains("showTimeId=301，categoryId=101"));
        assertTrue(rows.get(2).contains("2030-01-02 18:30") && rows.get(2).contains("余票 3")
                && rows.get(2).contains("showTimeId=302，categoryId=102"));
    }

    @Test
    void dependencyFailureDoesNotInventStock() {
        assertTrue(tools(client(Result.fail(ResultCode.SERVICE_UNAVAILABLE))).
                listTicketCategories(7L).startsWith("查询票档失败"));
    }

    @Test
    void retriesSameBookingWithOneTokenWithinTheTurn() {
        ProgramClient program = client(Result.ok(List.of(
                new TicketCategoryDTO(102L, 7L, "普通票", BigDecimal.TEN, 20, 3, 1, 302L))));
        UserClient users = (UserClient) Proxy.newProxyInstance(UserClient.class.getClassLoader(),
                new Class<?>[]{UserClient.class}, (proxy, method, args) -> Result.ok(List.of(
                        new TicketUserDTO(1L, 9L, "张三", 1, null, null),
                        new TicketUserDTO(2L, 9L, "李四", 1, null, null))));
        List<OrderCreateCommand> commands = new ArrayList<>();
        OrderClient orders = (OrderClient) Proxy.newProxyInstance(OrderClient.class.getClassLoader(),
                new Class<?>[]{OrderClient.class}, (proxy, method, args) -> {
                    commands.add((OrderCreateCommand) args[0]);
                    return Result.fail(ResultCode.SERVICE_UNAVAILABLE);
                });

        TicketTools turn = tools(program, orders, users);
        turn.createOrder(7L, 102L, 2, "李四，张三");
        turn.createOrder(7L, 102L, 2, "李四, 张三");
        turn.createOrder(7L, 102L, 1, "李四");
        tools(program, orders, users).createOrder(7L, 102L, 2, "李四，张三");

        assertEquals(List.of(2L, 1L), commands.getFirst().ticketUserIds());
        assertEquals(302L, commands.getFirst().showTimeId());
        assertEquals(commands.getFirst(), commands.get(1));
        assertNotEquals(commands.getFirst().clientToken(), commands.get(2).clientToken());
        assertNotEquals(commands.getFirst().clientToken(), commands.get(3).clientToken());
    }

    private TicketTools tools(ProgramClient program) {
        return tools(program, null, null);
    }

    private TicketTools tools(ProgramClient program, OrderClient orders, UserClient users) {
        ToolAuditRecorder audit = new ToolAuditRecorder(null) {
            @Override
            public void record(String toolName, Long userId, String chatId, long costMs, String result, Throwable error) {
            }
        };
        return new TicketTools(program, orders, users, 9L, "holdout", audit);
    }

    private ProgramClient client(Result<List<TicketCategoryDTO>> categories) {
        return (ProgramClient) Proxy.newProxyInstance(ProgramClient.class.getClassLoader(),
                new Class<?>[]{ProgramClient.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "listCategories" -> categories;
                    case "listShowTimes" -> Result.ok(List.of(
                            new ShowTimeDTO(301L, 7L, LocalDateTime.of(2030, 1, 1, 18, 30), 1),
                            new ShowTimeDTO(302L, 7L, LocalDateTime.of(2030, 1, 2, 18, 30), 1)));
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
