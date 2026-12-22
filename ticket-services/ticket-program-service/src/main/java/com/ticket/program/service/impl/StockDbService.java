package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

/** 整单扣减、释放和座位确认的本地事务。 */
@Service
public class StockDbService {

    private final StockInventory inventory;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final StockLogRepository stockLogRepository;
    private final SeatRepository seatRepository;
    private final StockReservationMapper stockReservationMapper;
    private final StockCacheTaskMapper stockCacheTaskMapper;
    private final ShowTimeResolver showTimes;
    private final SeatLayoutInitializer layout;
    private final boolean conditionalDeductEnabled;

    public StockDbService(StockInventory inventory, TicketCategoryRepository ticketCategoryRepository,
                          StockLogRepository stockLogRepository, SeatRepository seatRepository,
                          StockReservationMapper stockReservationMapper, StockCacheTaskMapper stockCacheTaskMapper,
                          ShowTimeResolver showTimes, SeatLayoutInitializer layout,
                          @Value("${ticket.program.stock.conditional-deduct-enabled:false}") boolean conditionalDeductEnabled) {
        this.inventory = inventory;
        this.ticketCategoryRepository = ticketCategoryRepository;
        this.stockLogRepository = stockLogRepository;
        this.seatRepository = seatRepository;
        this.stockReservationMapper = stockReservationMapper;
        this.stockCacheTaskMapper = stockCacheTaskMapper;
        this.showTimes = showTimes;
        this.layout = layout;
        this.conditionalDeductEnabled = conditionalDeductEnabled;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StockDeductResult deduct(StockDeductRequest request, SeatMode mode) {
        String number = request.orderNumber();
        String deductOperation = inventory.legacyOperation(number, StockLog.TYPE_DEDUCT);
        String releaseOperation = inventory.legacyOperation(number, StockLog.TYPE_RELEASE);
        stockReservationMapper.lock(number);
        List<StockLog> existing = stockLogRepository.findByOperationIds(List.of(deductOperation, releaseOperation));
        if (stockReservationMapper.isReleased(number) ||
                existing.stream().anyMatch(log -> releaseOperation.equals(log.operationId()))) {
            throw new BusinessException(ResultCode.CONFLICT, "该订单的库存已经释放");
        }
        // 幂等：同订单已有扣减流水时直接重放，不再重复扣库存
        return existing.stream().
                filter(log -> deductOperation.equals(log.operationId())).
                findFirst().
                map(previous -> inventory.replay(previous, request, mode)).
                orElseGet(() -> deductFirstTime(request, mode, number));
    }

    private StockDeductResult deductFirstTime(StockDeductRequest request, SeatMode mode, String number) {
        if (conditionalDeductEnabled && mode == SeatMode.NONE && request.showTimeId() != null) {
            return deductWithoutSeats(request, number);
        }
        // 节目/场次是不随库存变化的销售元数据，先在锁外读取，缩短票档行的锁持有时间。
        Program program = inventory.requireProgram(request.programId());
        ProgramShowTime show = showTimes.resolve(program.id(), request.showTimeId());
        // 只预读指定座位的布局。排队期间状态可能改变，可售性由锁内的条件更新裁决。
        List<Seat> requested = mode == SeatMode.SPECIFIC
                ? seatRepository.findSpecific(program.id(), request.categoryId(), show.id(), request.seatNos())
                : List.of();
        TicketCategory category = ticketCategoryRepository.findByIdForUpdate(request.categoryId()).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在"));
        inventory.verifySale(category, program, show);
        if (ticketCategoryRepository.deductStock(category.id(), request.quantity()) == 0) {
            throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
        }

        List<Seat> selected = switch (mode) {
            case NONE -> List.of();
            case AUTO -> selectAutomatic(layout.ensureLocked(program, category), request.quantity());
            case SPECIFIC -> inventory.selectSpecific(
                    requested.isEmpty() ? layout.ensureLocked(program, category) : requested, request.seatNos());
        };
        return recordDeduction(request, mode, number, category, show,
                category.remainStock() - request.quantity(), selected);
    }

    private StockDeductResult deductWithoutSeats(StockDeductRequest request, String number) {
        int updated = ticketCategoryRepository.deductAvailableStock(request.categoryId(), request.programId(),
                request.showTimeId(), request.quantity(), LocalDateTime.now());
        TicketCategory category = inventory.requireCategory(request.categoryId());
        if (updated == 0) {
            Program program = inventory.requireProgram(request.programId());
            ProgramShowTime show = showTimes.resolve(program.id(), request.showTimeId());
            inventory.verifySale(category, program, show);
            throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
        }
        // UPDATE 持有票档行锁直到提交，在事务内读取扣减后的余量。
        ProgramShowTime show = showTimes.resolve(request.programId(), request.showTimeId());
        return recordDeduction(request, SeatMode.NONE, number, category, show, category.remainStock(), List.of());
    }

    private StockDeductResult recordDeduction(StockDeductRequest request, SeatMode mode, String number,
                                              TicketCategory category, ProgramShowTime show, int remaining,
                                              List<Seat> selected) {
        List<String> seatNos = selected.stream().map(Seat::seatNo).toList();
        if (!seatNos.isEmpty() && seatRepository.lockSeats(category.id(), show.id(), seatNos, number) != seatNos.size()) {
            throw new BusinessException(ResultCode.CONFLICT, "所选座位已被占用，请刷新后重新选座");
        }
        StockLog log = new StockLog(SnowflakeIdGenerator.getInstance().nextId(), number,
                inventory.legacyOperation(number, StockLog.TYPE_DEDUCT), show.programId(), category.id(), request.quantity(),
                StockLog.TYPE_DEDUCT, remaining, mode.name(), String.join(",", seatNos), null,
                show.id(), show.showTime(), category.name(), category.price());
        stockLogRepository.insert(log);
        // 无座订单不改变座位状态，无需写座位缓存刷新任务，避免同一票档的热点任务行再次串行化。
        if (!selected.isEmpty()) {
            stockCacheTaskMapper.enqueue(category.id(), show.id());
        }
        return inventory.result(log, mode, selected.stream().map(seat -> seat.withStatus(Seat.LOCKED, number)).toList());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void release(StockReleaseRequest request) {
        String number = request.orderNumber();
        String deductOperation = inventory.legacyOperation(number, StockLog.TYPE_DEDUCT);
        String releaseOperation = inventory.legacyOperation(number, StockLog.TYPE_RELEASE);
        stockReservationMapper.lock(number);
        List<StockLog> existing = stockLogRepository.findByOperationIds(List.of(deductOperation, releaseOperation));
        if (stockReservationMapper.isReleased(number) ||
                existing.stream().anyMatch(log -> releaseOperation.equals(log.operationId()))) {
            return;
        }
        // 只有「有扣减流水且尚未释放」才回补；两条流水都缺失说明订单从未扣过库存，直接跳过
        existing.stream().
                filter(log -> deductOperation.equals(log.operationId())).
                findFirst().
                ifPresent(original -> restoreOutstandingStock(original, number, releaseOperation));
        // 订单请求先结束时，禁止仍在路上的同单扣减重新占票。
        stockReservationMapper.markReleased(number);
    }

    /** 部分退票已经回补的库存不能再由整单释放。 */
    private void restoreOutstandingStock(StockLog original, String number, String releaseOperation) {
        int remaining = inventory.netQuantity(stockLogRepository.findByOrderNumber(number),
                original.categoryId(), original.showTimeId());
        if (remaining == 0) {
            return;
        }
        if (ticketCategoryRepository.increaseStock(original.categoryId(), remaining) == 0) {
            throw new BusinessException(ResultCode.CONFLICT, "回补余票将超出总库存或票档不存在");
        }
        TicketCategory category = inventory.requireCategory(original.categoryId());
        boolean hasSeats = !original.seatInfo().isBlank();
        if (hasSeats) {
            seatRepository.releaseSeats(number);
        }
        stockLogRepository.insert(new StockLog(SnowflakeIdGenerator.getInstance().nextId(), number, releaseOperation,
                original.programId(), original.categoryId(), remaining, StockLog.TYPE_RELEASE, category.remainStock(),
                original.seatMode(), original.seatInfo(), null, category.showTimeId(),
                original.showTime(), original.categoryName(), original.unitPrice()));
        if (hasSeats) {
            stockCacheTaskMapper.enqueue(category.id(), category.showTimeId());
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void confirm(String orderNumber) {
        stockReservationMapper.lock(orderNumber);
        // 无扣减流水/无选座信息/已释放的订单都没有可确认的座位，直接跳过
        stockLogRepository.findByOperationId(inventory.legacyOperation(orderNumber, StockLog.TYPE_DEDUCT)).
                filter(log -> !log.seatInfo().isBlank()).
                filter(log -> !stockReservationMapper.isReleased(orderNumber)).
                ifPresent(log -> {
                    if (seatRepository.confirmSeats(orderNumber) > 0) {
                        TicketCategory category = inventory.requireCategory(log.categoryId());
                        stockCacheTaskMapper.enqueue(category.id(), category.showTimeId());
                    }
                });
    }

    private List<Seat> selectAutomatic(List<Seat> layout, int quantity) {
        List<Seat> unsold = layout.stream().filter(seat -> seat.status() == Seat.UNSOLD).
                sorted(Comparator.comparing(Seat::rowNo).thenComparing(Seat::colNo)).toList();
        if (unsold.size() < quantity) {
            throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
        }
        for (int index = 0; index + quantity <= unsold.size(); index++) {
            Seat first = unsold.get(index);
            Seat last = unsold.get(index + quantity - 1);
            if (first.rowNo().equals(last.rowNo()) && last.colNo() - first.colNo() == quantity - 1) {
                return unsold.subList(index, index + quantity);
            }
        }
        return unsold.subList(0, quantity);
    }
}
