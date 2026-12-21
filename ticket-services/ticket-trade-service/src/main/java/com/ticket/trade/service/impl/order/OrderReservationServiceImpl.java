package com.ticket.trade.service.impl.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderItem;
import com.ticket.trade.entity.order.OrderTicketUser;
import com.ticket.trade.service.order.OrderReservationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 校验购票人归属，按库存服务返回的定价与座位生成下单快照。 */
@Service
@RequiredArgsConstructor
public class OrderReservationServiceImpl implements OrderReservationService {

    private final ProgramClient programClient;
    private final OrderAdmissionService admissionService;
    private final SeatHold seatHold;

    @Override
    public Order reserve(String orderNumber, OrderCreateCommand command, List<TicketUserDTO> ticketUsers) {
        try {
            return reserveStock(orderNumber, command, ticketUsers);
        } finally {
            // 库存服务已有订单幂等与座位行锁，结束后无需继续占用短租约。
            seatHold.release(orderNumber, command);
        }
    }

    private Order reserveStock(String orderNumber, OrderCreateCommand command, List<TicketUserDTO> ticketUsers) {
        ProgramDTO program = Objects.requireNonNull(RemoteResults.requireSuccess(programClient.getProgram(command.programId())),
                "节目服务成功响应缺少节目数据");
        StockDeductRequest stockRequest = new StockDeductRequest(command.programId(), command.categoryId(), command.quantity(),
                orderNumber, command.seatNos(), SeatMode.valueOf(command.seatMode()), command.showTimeId());
        StockDeductResult stock = Objects.requireNonNull(RemoteResults.requireSuccess(programClient.deductStock(stockRequest)),
                "库存服务成功响应缺少扣减结果");
        return buildOrder(command, orderNumber, program, stock, ticketUsers);
    }

    @Override
    public void release(String number, OrderCreateCommand command) {
        admissionService.release(number);
        RemoteResults.requireSuccess(programClient.releaseStock(new StockReleaseRequest(
                command.programId(), command.categoryId(), command.quantity(), number)));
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
        // 与订单表 DATETIME 的秒精度一致，首次响应和后续查询使用同一时间。
        order.setCreateTime(LocalDateTime.now().withNano(0));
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
            String seatNo = assigned ? seats.get(index).seatNo() : null;
            tickets.add(new OrderTicketUser(user.id(), user.name(), user.idNumber(), seatInfo, seatNo));
        }
        return tickets;
    }

    private static String buildSeatInfo(SeatDTO seat) {
        return String.format("%s-%02d排-%02d座", seat.area(), seat.rowNo(), seat.colNo());
    }
}
