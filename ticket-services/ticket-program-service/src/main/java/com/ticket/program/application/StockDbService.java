package com.ticket.program.application;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.ProgramShowTime;
import com.ticket.program.domain.model.Seat;
import com.ticket.program.domain.model.StockLog;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.SeatRepository;
import com.ticket.program.domain.repository.StockLogRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.infrastructure.persistence.mapper.StockCacheTaskMapper;
import com.ticket.program.infrastructure.persistence.mapper.StockReservationMapper;
import com.ticket.program.infrastructure.persistence.mapper.TicketCategoryMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

@Service
public class StockDbService {

    /** 节目/票档在售状态（见 d_program.status 与 d_ticket_category.status 注释），停售后禁止继续扣减 */
    private static final int STATUS_ON_SALE = 1;

    private final ProgramRepository programs;
    private final TicketCategoryRepository categories;
    private final TicketCategoryMapper categoryMapper;
    private final StockLogRepository logs;
    private final SeatRepository seats;
    private final StockReservationMapper reservations;
    private final StockCacheTaskMapper cacheTasks;
    private final ShowTimeResolver showTimes;
    private final SeatLayoutInitializer layout;
    private final boolean conditionalDeductEnabled;

    public StockDbService(ProgramRepository programs, TicketCategoryRepository categories,
                          TicketCategoryMapper categoryMapper, StockLogRepository logs, SeatRepository seats,
                          StockReservationMapper reservations, StockCacheTaskMapper cacheTasks,
                          ShowTimeResolver showTimes, SeatLayoutInitializer layout,
                          @Value("${ticket.program.stock.conditional-deduct-enabled:false}") boolean conditionalDeductEnabled) {
        this.programs = programs;
        this.categories = categories;
        this.categoryMapper = categoryMapper;
        this.logs = logs;
        this.seats = seats;
        this.reservations = reservations;
        this.cacheTasks = cacheTasks;
        this.showTimes = showTimes;
        this.layout = layout;
        this.conditionalDeductEnabled = conditionalDeductEnabled;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StockDeductResult deduct(StockDeductRequest request, SeatMode mode) {
        String number = request.orderNumber();
        reservations.lock(number);
        if (reservations.isReleased(number) || logs.findByOrderNumberAndType(number, StockLog.TYPE_RELEASE).isPresent()) {
            throw new BusinessException(ResultCode.CONFLICT, "该订单的库存已经释放");
        }
        // 幂等：同订单已有扣减流水时直接重放，不再重复扣库存
        return logs.findByOrderNumberAndType(number, StockLog.TYPE_DEDUCT).
                map(previous -> replay(previous, request, mode)).
                orElseGet(() -> deductFirstTime(request, mode, number));
    }

    private StockDeductResult deductFirstTime(StockDeductRequest request, SeatMode mode, String number) {
        if (conditionalDeductEnabled && mode == SeatMode.NONE && request.showTimeId() != null) {
            return deductWithoutSeats(request, number);
        }
        if (categoryMapper.lockById(request.categoryId()) == null) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在");
        }
        TicketCategory category = requireCategory(request.categoryId());
        Program program = requireProgram(request.programId());
        ProgramShowTime show = showTimes.resolve(program.id(), request.showTimeId());
        verifySale(category, program, show);
        if (categories.deductStock(category.id(), request.quantity()) == 0) {
            throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
        }

        List<Seat> selected = mode == SeatMode.NONE ? List.of()
                : select(layout.ensure(program, category), request, mode);
        return recordDeduction(request, mode, number, category, show, category.remainStock() - request.quantity(), selected);
    }

    private StockDeductResult deductWithoutSeats(StockDeductRequest request, String number) {
        int updated = categories.deductAvailableStock(request.categoryId(), request.programId(), request.showTimeId(),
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
        if (!seatNos.isEmpty() && seats.lockSeats(category.id(), seatNos, number) != seatNos.size()) {
            throw new BusinessException(ResultCode.CONFLICT, "所选座位已被占用，请刷新后重新选座");
        }
        StockLog log = new StockLog(nextId(), number, show.programId(), category.id(), request.quantity(),
                StockLog.TYPE_DEDUCT, remaining, mode.name(), String.join(",", seatNos), null,
                show.id(), show.showTime(), category.name(), category.price());
        logs.insert(log);
        cacheTasks.enqueue(category.id(), show.id());
        return result(log, mode, selected.stream().map(seat -> seat.withStatus(Seat.LOCKED, number)).toList());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void release(StockReleaseRequest request) {
        String number = request.orderNumber();
        reservations.lock(number);
        if (reservations.isReleased(number)) {
            return;
        }
        // 只有「有扣减流水且尚未释放」才回补；两条流水都缺失说明订单从未扣过库存，直接跳过
        logs.findByOrderNumberAndType(number, StockLog.TYPE_DEDUCT).
                filter(original -> logs.findByOrderNumberAndType(number, StockLog.TYPE_RELEASE).isEmpty()).
                ifPresent(original -> {
                    if (categories.increaseStock(original.categoryId(), original.quantity()) == 0) {
                        throw new BusinessException(ResultCode.CONFLICT, "回补余票将超出总库存或票档不存在");
                    }
                    TicketCategory category = requireCategory(original.categoryId());
                    seats.releaseSeats(number);
                    logs.insert(new StockLog(nextId(), number, original.programId(), original.categoryId(), original.quantity(),
                            StockLog.TYPE_RELEASE, category.remainStock(), original.seatMode(), original.seatInfo(), null,
                            category.showTimeId(), original.showTime(), original.categoryName(), original.unitPrice()));
                    cacheTasks.enqueue(category.id(), category.showTimeId());
                });
        // 订单请求先结束时，禁止仍在路上的同单扣减重新占票。
        reservations.markReleased(number);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void confirm(String orderNumber) {
        reservations.lock(orderNumber);
        // 无扣减流水/无选座信息/已释放的订单都没有可确认的座位，直接跳过
        logs.findByOrderNumberAndType(orderNumber, StockLog.TYPE_DEDUCT).
                filter(log -> !log.seatInfo().isBlank()).
                filter(log -> !reservations.isReleased(orderNumber)).
                ifPresent(log -> {
                    if (seats.confirmSeats(orderNumber) > 0) {
                        TicketCategory category = requireCategory(log.categoryId());
                        cacheTasks.enqueue(category.id(), category.showTimeId());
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
                seats.findByProgramAndCategory(log.programId(), log.categoryId()), numbers);
        if (log.unitPrice() == null) {
            TicketCategory category = requireCategory(log.categoryId());
            ProgramShowTime show = showTimes.resolve(log.programId(), category.showTimeId());
            log = new StockLog(log.id(), log.orderNumber(), log.programId(), log.categoryId(), log.quantity(),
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

    private StockDeductResult result(StockLog log, SeatMode mode, List<Seat> selected) {
        return new StockDeductResult(log.orderNumber(), log.categoryId(), log.unitPrice(),
                log.unitPrice().multiply(BigDecimal.valueOf(log.quantity())), log.remainAfter(),
                selected.stream().map(seat -> new SeatDTO(seat.id(), seat.seatNo(), seat.rowNo(), seat.colNo(),
                        seat.area(), seat.price(), seat.status())).toList(),
                mode, log.showTimeId(), log.showTime(), log.categoryName());
    }

    private TicketCategory requireCategory(Long categoryId) {
        return categories.findById(categoryId).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在"));
    }

    private Program requireProgram(Long programId) {
        return programs.findById(programId).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND));
    }

    private long nextId() {
        return SnowflakeIdGenerator.getInstance().nextId();
    }
}
