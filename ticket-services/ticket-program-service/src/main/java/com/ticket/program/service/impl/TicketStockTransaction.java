package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.entity.Program;
import com.ticket.program.entity.ProgramShowTime;
import com.ticket.program.entity.Seat;
import com.ticket.program.entity.StockLog;
import com.ticket.program.entity.TicketCategory;
import com.ticket.program.mapper.StockCacheTaskMapper;
import com.ticket.program.mapper.StockReservationMapper;
import com.ticket.program.repository.SeatRepository;
import com.ticket.program.repository.StockLogRepository;
import com.ticket.program.repository.TicketCategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** 票级写入独立走事务代理，提交成功后才由调用方记录成功指标。 */
@Component
@RequiredArgsConstructor
class TicketStockTransaction {

    private final StockInventory inventory;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final StockLogRepository stockLogRepository;
    private final SeatRepository seatRepository;
    private final StockReservationMapper stockReservationMapper;
    private final StockCacheTaskMapper stockCacheTaskMapper;
    private final ShowTimeResolver showTimes;

    /**
     * 按票/改签占座：库存扣减与座位售出均使用 operationId 幂等；与旧整单扣减共用库存和座位表，
     * 但不占用订单整单的「已释放」标记，保证同一订单后续仍可继续按票释放。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StockDeductResult ticketDeduct(TicketStockDeductRequest request) {
        String number = request.orderNumber();
        stockReservationMapper.lock(number);
        java.util.Optional<StockLog> existing = stockLogRepository.findByOperationId(request.operationId());
        if (existing.isPresent()) {
            return replayTicketDeduct(existing.get(), request);
        }
        if (stockReservationMapper.isReleased(number)) {
            throw new BusinessException(ResultCode.CONFLICT, "该订单的库存已经释放");
        }
        TicketCategory category = inventory.requireCategory(request.categoryId());
        Program program = inventory.requireProgram(request.programId());
        ProgramShowTime show = showTimes.resolve(program.id(), request.showTimeId());
        inventory.verifySale(category, program, show);
        List<String> seatNos = normalizeSeatNos(request.seatNos(), request.quantity());
        if (ticketCategoryRepository.deductStock(category.id(), request.quantity()) == 0) {
            throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
        }
        SeatMode mode = seatNos.isEmpty() ? SeatMode.NONE : SeatMode.SPECIFIC;
        List<Seat> selected = List.of();
        if (!seatNos.isEmpty()) {
            if (seatRepository.sellSeats(category.id(), show.id(), seatNos, number) != seatNos.size()) {
                throw new BusinessException(ResultCode.CONFLICT, "所选座位已被占用，请刷新后重新选座");
            }
            List<Seat> layout = seatRepository.findByProgramAndCategory(program.id(), category.id());
            selected = inventory.selectSpecific(layout, seatNos).
                    stream().
                    map(seat -> seat.withStatus(Seat.SOLD, number)).
                    toList();
        }
        StockLog log = new StockLog(SnowflakeIdGenerator.getInstance().nextId(), number, request.operationId(),
                program.id(), category.id(), request.quantity(), StockLog.TYPE_DEDUCT, category.remainStock() - request.quantity(), mode.name(),
                String.join(",", seatNos), null, show.id(), show.showTime(), category.name(), category.price());
        stockLogRepository.insert(log);
        if (!selected.isEmpty()) {
            stockCacheTaskMapper.enqueue(category.id(), show.id());
        }
        return inventory.result(log, mode, selected);
    }

    /**
     * 按票/改签释放：校验该订单在目标场次/票档仍有可释放净数量后回补余票并回收指定座位。
     * 同一 operationId 重放直接返回，不重复增加库存。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ticketRelease(TicketStockReleaseRequest request) {
        String number = request.orderNumber();
        stockReservationMapper.lock(number);
        if (stockLogRepository.findByOperationId(request.operationId()).isPresent()
                || stockReservationMapper.isReleased(number)) {
            return;
        }
        TicketCategory category = inventory.requireCategory(request.categoryId());
        if (!Objects.equals(category.programId(), request.programId())
                || !Objects.equals(category.showTimeId(), request.showTimeId())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "票档不属于该场次");
        }
        int remaining = inventory.netQuantity(stockLogRepository.findByOrderNumber(number),
                category.id(), category.showTimeId());
        if (remaining < request.quantity()) {
            throw new BusinessException(ResultCode.CONFLICT, "该订单可释放的库存不足");
        }
        List<String> seatNos = normalizeSeatNos(request.seatNos(), request.quantity());
        if (ticketCategoryRepository.increaseStock(category.id(), request.quantity()) == 0) {
            throw new BusinessException(ResultCode.CONFLICT, "回补余票将超出总库存或票档不存在");
        }
        if (!seatNos.isEmpty() && seatRepository.releaseSpecificSeats(
                category.id(), category.showTimeId(), seatNos, number) != seatNos.size()) {
            throw new BusinessException(ResultCode.CONFLICT, "座位释放失败，可能已释放或不属于该订单");
        }
        TicketCategory updated = inventory.requireCategory(category.id());
        StockLog log = new StockLog(SnowflakeIdGenerator.getInstance().nextId(), number, request.operationId(),
                request.programId(), category.id(), request.quantity(), StockLog.TYPE_RELEASE, updated.remainStock(),
                seatNos.isEmpty() ? SeatMode.NONE.name() : SeatMode.SPECIFIC.name(), String.join(",", seatNos),
                null, category.showTimeId(), null, category.name(), category.price());
        stockLogRepository.insert(log);
        if (!seatNos.isEmpty()) {
            stockCacheTaskMapper.enqueue(category.id(), category.showTimeId());
        }
    }

    private StockDeductResult replayTicketDeduct(StockLog log, TicketStockDeductRequest request) {
        List<String> numbers = log.seatInfo() == null || log.seatInfo().isBlank()
                ? List.of() : Arrays.asList(log.seatInfo().split(","));
        if (!Objects.equals(log.programId(), request.programId())
                || !Objects.equals(log.categoryId(), request.categoryId())
                || !Objects.equals(log.quantity(), request.quantity())
                || !Objects.equals(log.showTimeId(), request.showTimeId())
                || (request.seatNos() != null && !request.seatNos().isEmpty()
                && !numbers.equals(normalizeSeatNos(request.seatNos(), request.quantity())))) {
            throw new BusinessException(ResultCode.CONFLICT, "同一操作号不能用于不同库存请求");
        }
        SeatMode mode = SeatMode.valueOf(log.seatMode());
        List<Seat> selected = numbers.isEmpty() ? List.of()
                : inventory.selectSpecific(
                        seatRepository.findByProgramAndCategory(log.programId(), log.categoryId()), numbers).
                stream().
                map(seat -> seat.withStatus(Seat.SOLD, log.orderNumber())).
                toList();
        return inventory.result(log, mode, selected);
    }

    private List<String> normalizeSeatNos(List<String> seatNos, int quantity) {
        if (seatNos == null || seatNos.isEmpty()) {
            return List.of();
        }
        List<String> distinct = seatNos.stream().
                filter(Objects::nonNull).
                map(String::trim).
                filter(value -> !value.isEmpty()).
                distinct().
                toList();
        if (distinct.size() != seatNos.size()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "座位号不能为空或重复");
        }
        if (distinct.size() != quantity) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "选座数量必须与票数一致");
        }
        return distinct;
    }
}
