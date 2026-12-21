package com.ticket.program.service.impl;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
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
import com.ticket.program.repository.ProgramRepository;
import com.ticket.program.repository.SeatRepository;
import com.ticket.program.repository.StockLogRepository;
import com.ticket.program.repository.TicketCategoryRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class StockDbService {

    /** 节目/票档在售状态（见 d_program.status 与 d_ticket_category.status 注释），停售后禁止继续扣减 */
    private static final int STATUS_ON_SALE = 1;

    private final ProgramRepository programRepository;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final StockLogRepository stockLogRepository;
    private final SeatRepository seatRepository;
    private final StockReservationMapper stockReservationMapper;
    private final StockCacheTaskMapper stockCacheTaskMapper;
    private final ShowTimeResolver showTimes;
    private final SeatLayoutInitializer layout;
    private final boolean conditionalDeductEnabled;

    public StockDbService(ProgramRepository programRepository, TicketCategoryRepository ticketCategoryRepository,
                          StockLogRepository stockLogRepository, SeatRepository seatRepository,
                          StockReservationMapper stockReservationMapper, StockCacheTaskMapper stockCacheTaskMapper,
                          ShowTimeResolver showTimes, SeatLayoutInitializer layout,
                          @Value("${ticket.program.stock.conditional-deduct-enabled:false}") boolean conditionalDeductEnabled) {
        this.programRepository = programRepository;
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
        String deductOperation = legacyOperation(number, StockLog.TYPE_DEDUCT);
        String releaseOperation = legacyOperation(number, StockLog.TYPE_RELEASE);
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
                map(previous -> replay(previous, request, mode)).
                orElseGet(() -> deductFirstTime(request, mode, number));
    }

    /**
     * 同一票档的无座库存批量扣减。一次事务只锁一次票档行，把多个订单的余量扣减合并成一条 UPDATE，
     * 每条订单仍独立校验幂等、写库存流水并返回结果；单条业务失败不抛异常，只有事务级失败才抛异常回滚。
     * <p>调用方必须保证 requests 中订单号不重复；批量事务按订单号排序锁定库存行，避免与单笔请求或另一批请求死锁。</p>
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<StockDeductOutcome> deductBatch(List<StockDeductRequest> requests, SeatMode mode) {
        if (mode != SeatMode.NONE) {
            throw new IllegalArgumentException("批量库存扣减只支持无座订单");
        }
        if (requests.isEmpty()) {
            return List.of();
        }
        Long categoryId = requests.getFirst().categoryId();
        if (requests.stream().anyMatch(request -> !Objects.equals(request.categoryId(), categoryId))) {
            throw new IllegalArgumentException("批量库存扣减的票档必须一致");
        }

        List<String> orderNumbers = requests.stream().map(StockDeductRequest::orderNumber).sorted().toList();
        stockReservationMapper.lockBatch(orderNumbers);
        Set<String> released = new HashSet<>(stockReservationMapper.findReleased(orderNumbers));

        List<String> operationIds = new ArrayList<>(requests.size() * 2);
        for (StockDeductRequest request : requests) {
            operationIds.add(legacyOperation(request.orderNumber(), StockLog.TYPE_DEDUCT));
            operationIds.add(legacyOperation(request.orderNumber(), StockLog.TYPE_RELEASE));
        }
        Map<String, StockLog> existingLogs = new HashMap<>();
        for (StockLog log : stockLogRepository.findByOperationIds(operationIds)) {
            existingLogs.put(log.operationId(), log);
        }

        StockDeductOutcome[] outcomes = new StockDeductOutcome[requests.size()];
        List<PendingBatchItem> pending = new ArrayList<>();
        for (int index = 0; index < requests.size(); index++) {
            StockDeductRequest request = requests.get(index);
            String number = request.orderNumber();
            String releaseOperation = legacyOperation(number, StockLog.TYPE_RELEASE);
            if (released.contains(number) || existingLogs.containsKey(releaseOperation)) {
                outcomes[index] = StockDeductOutcome.failure(ResultCode.CONFLICT.getCode(), "该订单的库存已经释放");
                continue;
            }
            StockLog previous = existingLogs.get(legacyOperation(number, StockLog.TYPE_DEDUCT));
            if (previous != null) {
                try {
                    outcomes[index] = StockDeductOutcome.success(replay(previous, request, mode));
                } catch (BusinessException e) {
                    outcomes[index] = StockDeductOutcome.failure(e.getCode(), e.getMessage());
                }
                continue;
            }
            pending.add(new PendingBatchItem(index, request));
        }

        if (!pending.isEmpty()) {
            Map<Long, Program> programsById = new HashMap<>();
            Map<String, ProgramShowTime> shows = new HashMap<>();
            List<CandidateBatchItem> candidates = new ArrayList<>();
            for (PendingBatchItem item : pending) {
                StockDeductRequest request = item.request();
                try {
                    Program program = programsById.computeIfAbsent(request.programId(), this::requireProgram);
                    String showKey = request.programId() + ":" + request.showTimeId();
                    ProgramShowTime show = shows.computeIfAbsent(showKey,
                            key -> showTimes.resolve(program.id(), request.showTimeId()));
                    candidates.add(new CandidateBatchItem(item.index(), request, program, show));
                } catch (BusinessException e) {
                    outcomes[item.index()] = StockDeductOutcome.failure(e.getCode(), e.getMessage());
                }
            }
            if (!candidates.isEmpty()) {
                TicketCategory category = ticketCategoryRepository.findByIdForUpdate(categoryId).orElse(null);
                if (category == null) {
                    for (CandidateBatchItem candidate : candidates) {
                        outcomes[candidate.index()] = StockDeductOutcome.failure(
                                ResultCode.PROGRAM_NOT_FOUND.getCode(), "票档不存在");
                    }
                } else {
                    allocateBatch(category, candidates, outcomes, mode);
                }
            }
        }
        return Arrays.asList(outcomes);
    }

    private void allocateBatch(TicketCategory category, List<CandidateBatchItem> candidates,
                               StockDeductOutcome[] outcomes, SeatMode mode) {
        int remain = category.remainStock() == null ? 0 : category.remainStock();
        int allocatedTotal = 0;
        List<CandidateBatchItem> allocated = new ArrayList<>();
        for (CandidateBatchItem candidate : candidates) {
            try {
                verifySale(category, candidate.program(), candidate.show());
            } catch (BusinessException e) {
                outcomes[candidate.index()] = StockDeductOutcome.failure(e.getCode(), e.getMessage());
                continue;
            }
            int quantity = candidate.request().quantity();
            if (remain < quantity) {
                outcomes[candidate.index()] = StockDeductOutcome.failure(
                        ResultCode.STOCK_NOT_ENOUGH.getCode(), ResultCode.STOCK_NOT_ENOUGH.getMessage());
                continue;
            }
            remain -= quantity;
            allocatedTotal += quantity;
            allocated.add(candidate);
        }
        if (allocatedTotal == 0) {
            return;
        }
        if (ticketCategoryRepository.deductStock(category.id(), allocatedTotal) == 0) {
            throw new IllegalStateException("批量扣减库存失败，票档余量在锁定后发生变化");
        }
        int allocatedRemain = category.remainStock();
        List<StockLog> newLogs = new ArrayList<>(allocated.size());
        for (CandidateBatchItem candidate : allocated) {
            int remainingAfter = allocatedRemain - candidate.request().quantity();
            StockLog log = new StockLog(nextId(), candidate.request().orderNumber(),
                    legacyOperation(candidate.request().orderNumber(), StockLog.TYPE_DEDUCT),
                    category.programId(), category.id(), candidate.request().quantity(), StockLog.TYPE_DEDUCT,
                    remainingAfter, mode.name(), "", null, candidate.show().id(), candidate.show().showTime(),
                    category.name(), category.price());
            newLogs.add(log);
            outcomes[candidate.index()] = StockDeductOutcome.success(result(log, mode, List.of()));
            allocatedRemain = remainingAfter;
        }
        // 仍在票档行锁事务内，但把逐单 INSERT 合并为一条多值 INSERT，显著缩短锁持有时间。
        stockLogRepository.insertAll(newLogs);
    }

    private record PendingBatchItem(int index, StockDeductRequest request) {
    }

    private record CandidateBatchItem(int index, StockDeductRequest request, Program program, ProgramShowTime show) {
    }

    private StockDeductResult deductFirstTime(StockDeductRequest request, SeatMode mode, String number) {
        if (conditionalDeductEnabled && mode == SeatMode.NONE && request.showTimeId() != null) {
            return deductWithoutSeats(request, number);
        }
        // 节目/场次是不随库存变化的销售元数据，先在锁外读取，缩短票档行的锁持有时间。
        Program program = requireProgram(request.programId());
        ProgramShowTime show = showTimes.resolve(program.id(), request.showTimeId());
        TicketCategory category = ticketCategoryRepository.findByIdForUpdate(request.categoryId()).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在"));
        verifySale(category, program, show);
        if (ticketCategoryRepository.deductStock(category.id(), request.quantity()) == 0) {
            throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
        }

        List<Seat> selected = mode == SeatMode.NONE ? List.of()
                : select(layout.ensure(program, category), request, mode);
        return recordDeduction(request, mode, number, category, show, category.remainStock() - request.quantity(), selected);
    }

    private StockDeductResult deductWithoutSeats(StockDeductRequest request, String number) {
        int updated = ticketCategoryRepository.deductAvailableStock(request.categoryId(), request.programId(), request.showTimeId(),
                request.quantity(), LocalDateTime.now());
        TicketCategory category = requireCategory(request.categoryId());
        if (updated == 0) {
            Program program = requireProgram(request.programId());
            ProgramShowTime show = showTimes.resolve(program.id(), request.showTimeId());
            verifySale(category, program, show);
            throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
        }
        // UPDATE 持有票档行锁直到提交，在事务内读取扣减后的余量。
        ProgramShowTime show = showTimes.resolve(request.programId(), request.showTimeId());
        return recordDeduction(request, SeatMode.NONE, number, category, show, category.remainStock(), List.of());
    }

    private void verifySale(TicketCategory category, Program program, ProgramShowTime show) {
        if (!Objects.equals(category.programId(), program.id()) || !Objects.equals(category.showTimeId(), show.id())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "票档不属于该场次");
        }
        if (!Integer.valueOf(STATUS_ON_SALE).equals(program.status())
                || !Integer.valueOf(STATUS_ON_SALE).equals(category.status())) {
            throw new BusinessException(ResultCode.PROGRAM_OFF_SALE, "节目或票档已停售");
        }
    }

    private StockDeductResult recordDeduction(StockDeductRequest request, SeatMode mode, String number,
                                              TicketCategory category, ProgramShowTime show, int remaining,
                                              List<Seat> selected) {
        List<String> seatNos = selected.stream().map(Seat::seatNo).toList();
        if (!seatNos.isEmpty() && seatRepository.lockSeats(category.id(), seatNos, number) != seatNos.size()) {
            throw new BusinessException(ResultCode.CONFLICT, "所选座位已被占用，请刷新后重新选座");
        }
        StockLog log = new StockLog(nextId(), number, legacyOperation(number, StockLog.TYPE_DEDUCT),
                show.programId(), category.id(), request.quantity(),
                StockLog.TYPE_DEDUCT, remaining, mode.name(), String.join(",", seatNos), null,
                show.id(), show.showTime(), category.name(), category.price());
        stockLogRepository.insert(log);
        // 无座订单不改变座位状态，无需写座位缓存刷新任务，避免同一票档的热点任务行再次串行化。
        if (!selected.isEmpty()) {
            stockCacheTaskMapper.enqueue(category.id(), show.id());
        }
        return result(log, mode, selected.stream().map(seat -> seat.withStatus(Seat.LOCKED, number)).toList());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void release(StockReleaseRequest request) {
        String number = request.orderNumber();
        String deductOperation = legacyOperation(number, StockLog.TYPE_DEDUCT);
        String releaseOperation = legacyOperation(number, StockLog.TYPE_RELEASE);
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
                ifPresent(original -> {
                    int remaining = netQuantity(stockLogRepository.findByOrderNumber(number),
                            original.categoryId(), original.showTimeId());
                    if (remaining > 0) {
                        if (ticketCategoryRepository.increaseStock(original.categoryId(), remaining) == 0) {
                            throw new BusinessException(ResultCode.CONFLICT, "回补余票将超出总库存或票档不存在");
                        }
                        TicketCategory category = requireCategory(original.categoryId());
                        boolean hasSeats = !original.seatInfo().isBlank();
                        if (hasSeats) {
                            seatRepository.releaseSeats(number);
                        }
                        stockLogRepository.insert(new StockLog(nextId(), number, releaseOperation, original.programId(),
                                original.categoryId(), remaining, StockLog.TYPE_RELEASE, category.remainStock(),
                                original.seatMode(), original.seatInfo(), null, category.showTimeId(),
                                original.showTime(), original.categoryName(), original.unitPrice()));
                        if (hasSeats) {
                            stockCacheTaskMapper.enqueue(category.id(), category.showTimeId());
                        }
                    }
                });
        // 订单请求先结束时，禁止仍在路上的同单扣减重新占票。
        stockReservationMapper.markReleased(number);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void confirm(String orderNumber) {
        stockReservationMapper.lock(orderNumber);
        // 无扣减流水/无选座信息/已释放的订单都没有可确认的座位，直接跳过
        stockLogRepository.findByOperationId(legacyOperation(orderNumber, StockLog.TYPE_DEDUCT)).
                filter(log -> !log.seatInfo().isBlank()).
                filter(log -> !stockReservationMapper.isReleased(orderNumber)).
                ifPresent(log -> {
                    if (seatRepository.confirmSeats(orderNumber) > 0) {
                        TicketCategory category = requireCategory(log.categoryId());
                        stockCacheTaskMapper.enqueue(category.id(), category.showTimeId());
                    }
                });
    }

    private StockDeductResult replay(StockLog log, StockDeductRequest request, SeatMode mode) {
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

    private List<Seat> select(List<Seat> layout, StockDeductRequest request, SeatMode mode) {
        List<Seat> unsold = layout.stream().filter(seat -> seat.status() == Seat.UNSOLD).
                sorted(Comparator.comparing(Seat::rowNo).thenComparing(Seat::colNo)).toList();
        if (mode == SeatMode.SPECIFIC) {
            return selectSpecific(unsold, request.seatNos());
        }
        int quantity = request.quantity();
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

    private List<Seat> selectSpecific(List<Seat> layout, List<String> numbers) {
        return numbers.stream().map(number -> layout.stream().filter(seat -> seat.seatNo().equals(number)).
                findFirst().orElseThrow(() -> new BusinessException(ResultCode.CONFLICT, "所选座位不可用"))).toList();
    }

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
        TicketCategory category = requireCategory(request.categoryId());
        Program program = requireProgram(request.programId());
        ProgramShowTime show = showTimes.resolve(program.id(), request.showTimeId());
        verifySale(category, program, show);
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
            selected = selectSpecific(seatRepository.findByProgramAndCategory(program.id(), category.id()), seatNos).
                    stream().
                    map(seat -> seat.withStatus(Seat.SOLD, number)).
                    toList();
        }
        StockLog log = new StockLog(nextId(), number, request.operationId(), program.id(), category.id(),
                request.quantity(), StockLog.TYPE_DEDUCT, category.remainStock() - request.quantity(), mode.name(),
                String.join(",", seatNos), null, show.id(), show.showTime(), category.name(), category.price());
        stockLogRepository.insert(log);
        if (!selected.isEmpty()) {
            stockCacheTaskMapper.enqueue(category.id(), show.id());
        }
        return result(log, mode, selected);
    }

    /**
     * 按票/改签释放：校验该订单在目标场次/票档仍有可释放净数量后回补余票并回收指定座位。
     * 同一 operationId 重放直接返回，不重复增加库存。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ticketRelease(TicketStockReleaseRequest request) {
        String number = request.orderNumber();
        stockReservationMapper.lock(number);
        if (stockLogRepository.findByOperationId(request.operationId()).isPresent() || stockReservationMapper.isReleased(number)) {
            return;
        }
        TicketCategory category = requireCategory(request.categoryId());
        if (!Objects.equals(category.programId(), request.programId())
                || !Objects.equals(category.showTimeId(), request.showTimeId())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "票档不属于该场次");
        }
        int remaining = netQuantity(stockLogRepository.findByOrderNumber(number), category.id(), category.showTimeId());
        if (remaining < request.quantity()) {
            throw new BusinessException(ResultCode.CONFLICT, "该订单可释放的库存不足");
        }
        List<String> seatNos = normalizeSeatNos(request.seatNos(), request.quantity());
        if (ticketCategoryRepository.increaseStock(category.id(), request.quantity()) == 0) {
            throw new BusinessException(ResultCode.CONFLICT, "回补余票将超出总库存或票档不存在");
        }
        if (!seatNos.isEmpty() && seatRepository.releaseSpecificSeats(category.id(), category.showTimeId(), seatNos, number)
                != seatNos.size()) {
            throw new BusinessException(ResultCode.CONFLICT, "座位释放失败，可能已释放或不属于该订单");
        }
        TicketCategory updated = requireCategory(category.id());
        StockLog log = new StockLog(nextId(), number, request.operationId(), request.programId(), category.id(),
                request.quantity(), StockLog.TYPE_RELEASE, updated.remainStock(),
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
                : selectSpecific(seatRepository.findByProgramAndCategory(log.programId(), log.categoryId()), numbers).
                stream().
                map(seat -> seat.withStatus(Seat.SOLD, log.orderNumber())).
                toList();
        return result(log, mode, selected);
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

    private int netQuantity(List<StockLog> orderLogs, Long categoryId, Long showTimeId) {
        int net = 0;
        for (StockLog log : orderLogs) {
            if (!Objects.equals(log.categoryId(), categoryId) || !Objects.equals(log.showTimeId(), showTimeId)) {
                continue;
            }
            net += Objects.equals(log.type(), StockLog.TYPE_DEDUCT) ? log.quantity() : -log.quantity();
        }
        return Math.max(net, 0);
    }

    private String legacyOperation(String orderNumber, int type) {
        return orderNumber + ":" + type;
    }

    private StockDeductResult result(StockLog log, SeatMode mode, List<Seat> selected) {
        return new StockDeductResult(log.orderNumber(), log.categoryId(), log.unitPrice(),
                log.unitPrice().multiply(BigDecimal.valueOf(log.quantity())), log.remainAfter(),
                selected.stream().map(seat -> new SeatDTO(seat.id(), seat.seatNo(), seat.rowNo(), seat.colNo(),
                        seat.area(), seat.price(), seat.status())).toList(),
                mode, log.showTimeId(), log.showTime(), log.categoryName());
    }

    private TicketCategory requireCategory(Long categoryId) {
        return ticketCategoryRepository.findById(categoryId).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在"));
    }

    private Program requireProgram(Long programId) {
        return programRepository.findById(programId).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND));
    }

    private long nextId() {
        return SnowflakeIdGenerator.getInstance().nextId();
    }
}
