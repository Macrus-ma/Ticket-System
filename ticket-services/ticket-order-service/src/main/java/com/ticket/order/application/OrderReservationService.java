package com.ticket.order.application;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.enums.OrderStatus;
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
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.order.application.event.OrderCreateEvent;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.model.OrderTicketUser;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 校验购票人归属，按库存服务返回的定价与座位生成下单快照。 */
@Service
public class OrderReservationService {

    private final UserClient userClient;
    private final ProgramClient programClient;
    private final TaskTracing tracing;

    public OrderReservationService(UserClient userClient, ProgramClient programClient, TaskTracing tracing) {
        this.userClient = userClient;
        this.programClient = programClient;
        this.tracing = tracing;
    }

    OrderCreateEvent reserve(String orderNumber, OrderCreateCommand command) {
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

    void release(String number, OrderCreateCommand command) {
        RemoteResults.requireSuccess(programClient.releaseStock(new StockReleaseRequest(
                command.programId(), command.categoryId(), command.quantity(), number)));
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
        // 保存下单事件的发生时间，数据库另行记录实际落库时间。
        order.setCreateTime(LocalDateTime.now());
        order.setItems(List.of(new OrderItem(command.categoryId(), stock.categoryName(), stock.unitPrice(), command.quantity())));
        order.setTickets(buildTicketSnapshots(ticketUsers, stock.seats(), SeatMode.valueOf(command.seatMode())));
        return order;
    }

    static List<OrderTicketUser> buildTicketSnapshots(List<TicketUserDTO> ticketUsers, List<SeatDTO> seats,
                                                      SeatMode mode) {
        boolean assigned = mode != SeatMode.NONE;
        if (assigned && (seats == null || seats.size() != ticketUsers.size())) {
            throw new IllegalStateException("库存服务返回的座位数量与购票人数量不符");
        }
        List<OrderTicketUser> tickets = new ArrayList<>(ticketUsers.size());
        for (int index = 0; index < ticketUsers.size(); index++) {
            TicketUserDTO user = ticketUsers.get(index);
            String seatInfo = assigned ? buildSeatInfo(seats.get(index)) : "未指定座位";
            tickets.add(new OrderTicketUser(user.id(), user.name(), user.idNumber(), seatInfo));
        }
        return tickets;
    }

    private static String buildSeatInfo(SeatDTO seat) {
        return String.format("%s-%02d排-%02d座", seat.area(), seat.rowNo(), seat.colNo());
    }
}
