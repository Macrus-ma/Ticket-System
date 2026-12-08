package com.ticket.program.application;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.SeatMapDTO;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.Seat;
import com.ticket.program.domain.model.StockLog;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.SeatCacheRepository;
import com.ticket.program.domain.repository.SeatRepository;
import com.ticket.program.domain.repository.StockCacheRepository;
import com.ticket.program.domain.repository.StockLogRepository;
import com.ticket.program.domain.service.StockDomainService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 选座应用服务。
 * <p>
 * 座位图懒生成：第一次访问/下单时按票档总库存生成固定布局（每排 20 座）写入 d_seat，
 * 并把未售座位写入 Redis 未售 Hash；之后所有状态迁移都走三个 Hash + Lua。
 * <p>
 * 三 Hash 语义：未售 Hash 存座位信息，锁定/已售 Hash 存 {@code orderNumber|座位信息}，
 * 状态迁移用 value 前缀做归属校验，避免参考实现“脚本无 CAS、乱序破坏状态”的问题。
 */
@Service
public class SeatApplicationService {

    private static final Logger log = LoggerFactory.getLogger(SeatApplicationService.class);

    /** 座位图固定每排座位数，末排可能不足 */
    private static final int SEATS_PER_ROW = 20;
    private static final StockDomainService STOCK_DOMAIN_SERVICE = new StockDomainService();

    private final SeatRepository seatRepository;
    private final SeatCacheRepository seatCacheRepository;
    private final StockCacheRepository stockCacheRepository;
    private final StockLogRepository stockLogRepository;
    private final com.ticket.program.domain.repository.ProgramRepository programRepository;
    private final com.ticket.program.domain.repository.TicketCategoryRepository ticketCategoryRepository;

    public SeatApplicationService(SeatRepository seatRepository,
                                  SeatCacheRepository seatCacheRepository,
                                  StockCacheRepository stockCacheRepository,
                                  StockLogRepository stockLogRepository,
                                  com.ticket.program.domain.repository.ProgramRepository programRepository,
                                  com.ticket.program.domain.repository.TicketCategoryRepository ticketCategoryRepository) {
        this.seatRepository = seatRepository;
        this.seatCacheRepository = seatCacheRepository;
        this.stockCacheRepository = stockCacheRepository;
        this.stockLogRepository = stockLogRepository;
        this.programRepository = programRepository;
        this.ticketCategoryRepository = ticketCategoryRepository;
    }

    /**
     * 对外查询座位图入口：校验节目/票档归属后返回实时座位图。
     */
    public SeatMapDTO getSeatMap(Long programId, Long categoryId) {
        Program program = programRepository.findById(programId)
                .orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND));
        TicketCategory category = ticketCategoryRepository.findById(categoryId)
                .orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在"));
        if (!Objects.equals(category.programId(), programId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "票档不属于该节目");
        }
        return getSeatMap(program, category);
    }

    /**
     * 查询座位图：布局来自 DB（首次生成），实时状态来自 Redis 三 Hash。
     */
    public SeatMapDTO getSeatMap(Program program, TicketCategory category) {
        List<Seat> layout = ensureLayout(program, category);
        Map<String, Integer> redisStatus = seatCacheRepository.readStatus(program.id(), category.id());
        Map<String, Integer> status = redisStatus.isEmpty()
                ? layout.stream().collect(java.util.stream.Collectors.toMap(Seat::seatNo, Seat::status,
                        (first, second) -> first))
                : redisStatus;
        List<SeatDTO> seats = layout.stream()
                .map(seat -> toDTO(seat.withStatus(
                        status.getOrDefault(seat.seatNo(), Seat.UNSOLD), seat.orderNumber())))
                .toList();
        int remain = seatCacheRepository.readRemain(program.id(), category.id());
        int rows = layout.stream().map(Seat::rowNo).max(Comparator.naturalOrder()).orElse(0);
        return new SeatMapDTO(program.id(), category.id(), category.name(), category.price(),
                rows, SEATS_PER_ROW, layout.size(), remain >= 0 ? remain : category.remainStock(), seats);
    }

    /** 座位布局懒生成 + 缓存初始化（幂等） */
    public List<Seat> ensureLayout(Program program, TicketCategory category) {
        Duration ttl = STOCK_DOMAIN_SERVICE.stockTtl(program.showTime());
        List<Seat> layout = seatRepository.findByProgramAndCategory(program.id(), category.id());
        if (layout.isEmpty()) {
            layout = generateLayout(program, category);
            try {
                seatRepository.batchInsert(layout);
            } catch (DuplicateKeyException e) {
                // 并发首次访问：另一个请求已经生成，直接读取已落库布局
                layout = seatRepository.findByProgramAndCategory(program.id(), category.id());
            }
        }
        if (!seatCacheRepository.isInitialized(program.id(), category.id())) {
            seatCacheRepository.initialize(program.id(), category.id(), layout, ttl);
        }
        return layout;
    }

    /**
     * 选座并锁定：调用 seat_deduct.lua，返回实际锁定座位与扣减后余量。
     */
    public SeatSelection selectAndLock(Program program, TicketCategory category, int quantity,
                                       List<String> seatNos, SeatMode seatMode, String orderNumber) {
        List<Seat> layout = ensureLayout(program, category);
        boolean autoAssign = seatMode == SeatMode.AUTO;
        if (!autoAssign) {
            if (seatNos == null || seatNos.size() != quantity) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "选座数量与购票数量不一致");
            }
        }
        SeatCacheRepository.SeatDeductOutcome outcome = seatCacheRepository.deduct(
                program.id(), category.id(), orderNumber, quantity, autoAssign ? null : seatNos, autoAssign);
        if (!outcome.success()) {
            if (outcome.code() == SeatCacheRepository.CODE_NOT_ENOUGH) {
                throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
            }
            if (outcome.code() == SeatCacheRepository.CODE_SEAT_UNAVAILABLE) {
                throw new BusinessException(ResultCode.CONFLICT, "所选座位已被占用，请刷新后重新选座");
            }
            if (outcome.code() == SeatCacheRepository.CODE_STOCK_MISSING) {
                throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "座位缓存未就绪，请稍后重试");
            }
            throw new BusinessException(ResultCode.CONFLICT, "选座失败，请稍后重试");
        }
        List<String> lockedSeatNos = parseCsv(outcome.seatNosCsv());
        Map<String, Seat> seatIndex = new HashMap<>();
        layout.forEach(seat -> seatIndex.put(seat.seatNo(), seat));
        List<SeatDTO> lockedSeats = new ArrayList<>(lockedSeatNos.size());
        for (String seatNo : lockedSeatNos) {
            Seat seat = seatIndex.get(seatNo);
            if (seat == null) {
                throw new BusinessException(ResultCode.INTERNAL_ERROR, "座位布局与缓存不一致");
            }
            lockedSeats.add(toDTO(seat.withStatus(Seat.LOCKED, orderNumber)));
        }
        return new SeatSelection(outcome.remainAfter(), lockedSeats, lockedSeatNos);
    }

    /** 数据库事务失败时把本次锁定的座位与余票回滚回未售 */
    public void restoreSelection(Long programId, Long categoryId, String orderNumber, List<String> seatNos) {
        if (seatNos == null || seatNos.isEmpty()) {
            return;
        }
        try {
            seatCacheRepository.release(programId, categoryId, orderNumber, seatNos);
        } catch (RuntimeException e) {
            log.error("回滚锁定座位失败，等待对账任务兜底 orderNumber={}", orderNumber, e);
        }
    }

    /** 支付成功：锁定 → 已售（Redis + DB），按订单号幂等 */
    public void confirmSeats(String orderNumber) {
        StockLog deductLog = stockLogRepository.findByOrderNumberAndType(orderNumber, StockLog.TYPE_DEDUCT)
                .orElse(null);
        if (deductLog == null || isSeatModeNone(deductLog.seatMode())) {
            return;
        }
        List<String> seatNos = parseCsv(deductLog.seatInfo());
        if (seatNos.isEmpty()) {
            return;
        }
        int migrated = seatCacheRepository.confirm(deductLog.programId(), deductLog.categoryId(), orderNumber, seatNos);
        int dbUpdated = seatRepository.confirmSeats(orderNumber);
        if (migrated < seatNos.size() || dbUpdated < seatNos.size()) {
            log.warn("座位确认数量不一致 orderNumber={} expected={} redis={} db={}",
                    orderNumber, seatNos.size(), migrated, dbUpdated);
        }
    }

    /**
     * 取消/退款：锁定或已售 → 未售并回补余票。返回回补后的余票（-1 表示缓存缺失）。
     * 数据库座位状态由调用方在同一事务内重置。
     */
    public int releaseSeats(StockLog deductLog) {
        List<String> seatNos = parseCsv(deductLog.seatInfo());
        if (seatNos.isEmpty()) {
            return -1;
        }
        return seatCacheRepository.release(deductLog.programId(), deductLog.categoryId(),
                deductLog.orderNumber(), seatNos);
    }

    /** 重复请求时按流水回放座位快照 */
    public List<SeatDTO> loadSeatDTOs(Long programId, Long categoryId, String seatInfo) {
        List<String> seatNos = parseCsv(seatInfo);
        if (seatNos.isEmpty()) {
            return List.of();
        }
        Map<String, Seat> seatIndex = new HashMap<>();
        seatRepository.findByProgramAndCategory(programId, categoryId)
                .forEach(seat -> seatIndex.put(seat.seatNo(), seat));
        List<SeatDTO> result = new ArrayList<>(seatNos.size());
        for (String seatNo : seatNos) {
            Seat seat = seatIndex.get(seatNo);
            if (seat != null) {
                result.add(toDTO(seat));
            }
        }
        return result;
    }

    public static List<String> parseCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String part : csv.split(",")) {
            if (!part.isBlank()) {
                result.add(part.trim());
            }
        }
        return result;
    }

    public static boolean isSeatModeNone(String seatMode) {
        return seatMode == null || seatMode.isBlank() || SeatMode.NONE.name().equalsIgnoreCase(seatMode);
    }

    public static boolean isSeatModeNone(SeatMode seatMode) {
        return seatMode == null || seatMode == SeatMode.NONE;
    }

    private List<Seat> generateLayout(Program program, TicketCategory category) {
        int total = category.totalStock() == null ? 0 : category.totalStock();
        int rows = (total + SEATS_PER_ROW - 1) / SEATS_PER_ROW;
        List<Seat> seats = new ArrayList<>(total);
        int generated = 0;
        for (int row = 1; row <= rows && generated < total; row++) {
            int cols = Math.min(SEATS_PER_ROW, total - generated);
            for (int col = 1; col <= cols; col++) {
                String seatNo = String.format("%d-%03d-%03d", category.id(), row, col);
                seats.add(new Seat(
                        SnowflakeIdGenerator.getInstance().nextId(),
                        program.id(),
                        category.id(),
                        seatNo,
                        row,
                        col,
                        category.name(),
                        category.price(),
                        Seat.UNSOLD,
                        null));
                generated++;
            }
        }
        log.info("生成座位布局 programId={} categoryId={} total={} rows={}",
                program.id(), category.id(), total, rows);
        return seats;
    }

    private SeatDTO toDTO(Seat seat) {
        return new SeatDTO(seat.id(), seat.seatNo(), seat.rowNo(), seat.colNo(),
                seat.area(), seat.price(), seat.status());
    }

    /**
     * 选座结果。
     *
     * @param remainAfter 扣减后余票
     * @param seats       锁定的座位快照
     * @param seatNos     锁定的座位号
     */
    public record SeatSelection(int remainAfter, List<SeatDTO> seats, List<String> seatNos) {
    }
}
