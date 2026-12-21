package com.ticket.program.service.impl;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.entity.Program;
import com.ticket.program.entity.ProgramShowTime;
import com.ticket.program.entity.Seat;
import com.ticket.program.entity.StockLog;
import com.ticket.program.entity.TicketCategory;
import com.ticket.program.repository.ProgramRepository;
import com.ticket.program.repository.SeatRepository;
import com.ticket.program.repository.TicketCategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** 各库存事务共用相同的销售校验、流水重放和净数量口径，随调用方事务读取。 */
@Component
@RequiredArgsConstructor
class StockInventory {

    /** 节目/票档在售状态（见 d_program.status 与 d_ticket_category.status 注释），停售后禁止继续扣减 */
    private static final int STATUS_ON_SALE = 1;

    private final ProgramRepository programRepository;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final SeatRepository seatRepository;
    private final ShowTimeResolver showTimes;

    TicketCategory requireCategory(Long categoryId) {
        return ticketCategoryRepository.findById(categoryId).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在"));
    }

    Program requireProgram(Long programId) {
        return programRepository.findById(programId).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND));
    }

    void verifySale(TicketCategory category, Program program, ProgramShowTime show) {
        if (!Objects.equals(category.programId(), program.id()) || !Objects.equals(category.showTimeId(), show.id())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "票档不属于该场次");
        }
        if (!Integer.valueOf(STATUS_ON_SALE).equals(program.status())
                || !Integer.valueOf(STATUS_ON_SALE).equals(category.status())) {
            throw new BusinessException(ResultCode.PROGRAM_OFF_SALE, "节目或票档已停售");
        }
    }

    StockDeductResult replay(StockLog log, StockDeductRequest request, SeatMode mode) {
        if (!Objects.equals(log.programId(), request.programId()) || !Objects.equals(log.categoryId(), request.categoryId())
                || !Objects.equals(log.quantity(), request.quantity()) || !mode.name().equals(log.seatMode())
                || (request.showTimeId() != null && !Objects.equals(log.showTimeId(), request.showTimeId()))) {
            throw new BusinessException(ResultCode.CONFLICT, "同一订单号不能用于不同库存请求");
        }
        List<String> numbers = log.seatInfo().isBlank() ? List.of() : Arrays.asList(log.seatInfo().split(","));
        if (mode == SeatMode.SPECIFIC && !numbers.equals(request.seatNos())) {
            throw new BusinessException(ResultCode.CONFLICT, "同一订单号不能更换座位");
        }
        List<Seat> selected = numbers.isEmpty() ? List.of() : selectSpecific(
                seatRepository.findByProgramAndCategory(log.programId(), log.categoryId()), numbers);
        if (log.unitPrice() == null) {
            TicketCategory category = requireCategory(log.categoryId());
            ProgramShowTime show = showTimes.resolve(log.programId(), category.showTimeId());
            log = new StockLog(log.id(), log.orderNumber(), log.operationId(), log.programId(), log.categoryId(), log.quantity(),
                    log.type(), log.remainAfter(), log.seatMode(), log.seatInfo(), log.createTime(),
                    show.id(), show.showTime(), category.name(), category.price());
        }
        return result(log, mode, selected);
    }

    List<Seat> selectSpecific(List<Seat> layout, List<String> numbers) {
        return numbers.stream().map(number -> layout.stream().filter(seat -> seat.seatNo().equals(number)).
                findFirst().orElseThrow(() -> new BusinessException(ResultCode.CONFLICT, "所选座位不可用"))).toList();
    }

    int netQuantity(List<StockLog> orderLogs, Long categoryId, Long showTimeId) {
        int net = 0;
        for (StockLog log : orderLogs) {
            if (!Objects.equals(log.categoryId(), categoryId) || !Objects.equals(log.showTimeId(), showTimeId)) {
                continue;
            }
            net += Objects.equals(log.type(), StockLog.TYPE_DEDUCT) ? log.quantity() : -log.quantity();
        }
        return Math.max(net, 0);
    }

    String legacyOperation(String orderNumber, int type) {
        return orderNumber + ":" + type;
    }

    StockDeductResult result(StockLog log, SeatMode mode, List<Seat> selected) {
        return new StockDeductResult(log.orderNumber(), log.categoryId(), log.unitPrice(),
                log.unitPrice().multiply(BigDecimal.valueOf(log.quantity())), log.remainAfter(),
                selected.stream().map(seat -> new SeatDTO(seat.id(), seat.seatNo(), seat.rowNo(), seat.colNo(),
                        seat.area(), seat.price(), seat.status())).toList(),
                mode, log.showTimeId(), log.showTime(), log.categoryName());
    }
}
