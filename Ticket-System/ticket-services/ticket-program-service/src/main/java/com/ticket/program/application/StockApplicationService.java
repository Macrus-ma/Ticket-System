package com.ticket.program.application;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.StockLog;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.StockCacheRepository;
import com.ticket.program.domain.repository.StockLogRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.domain.service.StockDomainService;
import com.ticket.program.infrastructure.metrics.StockMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 库存应用服务：编排“预扣 SETNX → Redis Lua 原子扣减 → DB 事务同步 → 失败补偿”。
 * <p>
 * 一致性原则：Redis 是扣减权威，DB 余量与流水用于对账；任何一步失败都必须把 Redis 回滚到操作前状态，
 * 宁可少卖也不能出现“有扣减无订单”。重复请求通过 Redis SETNX + d_stock_log 唯一索引双保险幂等。
 * <p>
 * 选座模式（SPECIFIC/AUTO）下，余票与座位在同一个 Lua 中原子扣减，DB 侧在同一个事务里
 * 更新票档余量、d_seat 状态与 d_stock_log，失败时回滚 Redis 座位与余票。
 */
@Service
public class StockApplicationService {

    private static final Logger log = LoggerFactory.getLogger(StockApplicationService.class);

    /** 预扣记录 TTL 24 小时：覆盖最长的订单存活周期，同时作为重复扣减的第一道幂等闸门 */
    private static final Duration DEDUCT_KEY_TTL = Duration.ofHours(24);

    private final ProgramRepository programRepository;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final StockLogRepository stockLogRepository;
    private final StockCacheRepository stockCacheRepository;
    private final StockDbService stockDbService;
    private final SeatApplicationService seatApplicationService;
    private final StockMetrics stockMetrics;
    private final StockDomainService stockDomainService = new StockDomainService();

    public StockApplicationService(ProgramRepository programRepository,
                                   TicketCategoryRepository ticketCategoryRepository,
                                   StockLogRepository stockLogRepository,
                                   StockCacheRepository stockCacheRepository,
                                   StockDbService stockDbService,
                                   SeatApplicationService seatApplicationService,
                                   StockMetrics stockMetrics) {
        this.programRepository = programRepository;
        this.ticketCategoryRepository = ticketCategoryRepository;
        this.stockLogRepository = stockLogRepository;
        this.stockCacheRepository = stockCacheRepository;
        this.stockDbService = stockDbService;
        this.seatApplicationService = seatApplicationService;
        this.stockMetrics = stockMetrics;
    }

    /**
     * 库存扣减入口。
     * <p>
     * 只在这里包一层指标计数：业务逻辑原样保存在 {@link #doDeduct} 里，
     * 异常仍按原类型抛出，调用方行为与加指标前完全一致。
     * </p>
     */
    public StockDeductResult deduct(StockDeductRequest request) {
        try {
            StockDeductResult result = doDeduct(request);
            stockMetrics.countDeduct(StockMetrics.RESULT_SUCCESS);
            return result;
        } catch (BusinessException e) {
            // 只有余票不足是可预期的业务失败，其余业务异常（节目下架、参数冲突等）都归入 error 便于告警
            boolean notEnough = e.getCode() == ResultCode.STOCK_NOT_ENOUGH.getCode();
            stockMetrics.countDeduct(notEnough ? StockMetrics.RESULT_NOT_ENOUGH : StockMetrics.RESULT_ERROR);
            throw e;
        } catch (RuntimeException e) {
            stockMetrics.countDeduct(StockMetrics.RESULT_ERROR);
            throw e;
        }
    }

    /**
     * 库存释放入口。同样只在最外层计数，保证原有的幂等与补偿逻辑不变。
     */
    public void release(StockReleaseRequest request) {
        try {
            doRelease(request);
            stockMetrics.countRelease(StockMetrics.RESULT_SUCCESS);
        } catch (BusinessException e) {
            stockMetrics.countRelease(StockMetrics.RESULT_ERROR);
            throw e;
        } catch (RuntimeException e) {
            stockMetrics.countRelease(StockMetrics.RESULT_ERROR);
            throw e;
        }
    }

    private StockDeductResult doDeduct(StockDeductRequest request) {
        SeatMode seatMode = request.seatMode() == null ? SeatMode.NONE : request.seatMode();
        validateSeatRequest(request, seatMode);
        stockDomainService.validateDeduct(request.programId(), request.categoryId(),
                request.quantity(), request.orderNumber());
        String orderNumber = request.orderNumber();

        boolean acquired = stockCacheRepository.tryAcquireDeductKey(orderNumber, buildPayload(request, seatMode), DEDUCT_KEY_TTL);
        if (!acquired) {
            // 同一订单号并发/重复请求：以流水为准返回原结果，找不到流水说明首笔还在处理中
            return reuseDeductResult(request);
        }

        boolean redisDeducted = false;
        boolean seatDeducted = false;
        List<String> lockedSeatNos = List.of();
        try {
            TicketCategory category = loadCategory(request.programId(), request.categoryId());
            Program program = programRepository.findById(request.programId())
                    .orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND));
            if (program.status() == null || program.status() != 1) {
                throw new BusinessException(ResultCode.PROGRAM_OFF_SALE);
            }

            long remainAfter;
            List<SeatDTO> lockedSeats = List.of();
            if (seatMode == SeatMode.NONE) {
                remainAfter = deductFromCache(program, request);
                if (remainAfter < 0) {
                    releaseDeductKeyQuietly(orderNumber);
                    throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
                }
                redisDeducted = true;
            } else {
                // 选座依赖余票 hash 与座位 hash 同时存在：余票 hash 未初始化时先从 DB 回填
                if (!stockCacheRepository.isInitialized(request.programId())) {
                    initializeStock(program);
                }
                SeatApplicationService.SeatSelection selection =
                        seatApplicationService.selectAndLock(program, category, request.quantity(),
                                request.seatNos(), seatMode, orderNumber);
                remainAfter = selection.remainAfter();
                lockedSeatNos = selection.seatNos();
                lockedSeats = selection.seats();
                redisDeducted = true;
                seatDeducted = true;
            }

            return stockDbService.deductAndLog(orderNumber, request.programId(), request.categoryId(),
                    request.quantity(), remainAfter, category.price(), lockedSeatNos, lockedSeats, seatMode);
        } catch (DuplicateKeyException e) {
            // 唯一索引兜底：DB 事务已回滚，把本次多扣的 Redis 余票/座位回滚，再按已存在流水返回
            if (seatDeducted) {
                seatApplicationService.restoreSelection(request.programId(), request.categoryId(),
                        orderNumber, lockedSeatNos);
            } else if (redisDeducted) {
                restoreQuietly(request);
            }
            return reuseDeductResult(request);
        } catch (RuntimeException e) {
            if (seatDeducted) {
                seatApplicationService.restoreSelection(request.programId(), request.categoryId(),
                        orderNumber, lockedSeatNos);
            } else if (redisDeducted) {
                restoreQuietly(request);
            }
            releaseDeductKeyQuietly(orderNumber);
            if (e instanceof BusinessException businessException) {
                throw businessException;
            }
            log.error("库存扣减失败 orderNumber={} programId={} categoryId={} quantity={} seatMode={}",
                    orderNumber, request.programId(), request.categoryId(), request.quantity(), seatMode, e);
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "库存扣减失败，请稍后重试");
        }
    }

    private void doRelease(StockReleaseRequest request) {
        String orderNumber = request.orderNumber();
        stockDomainService.validateRelease(request.programId(), request.categoryId(),
                request.quantity(), orderNumber);

        // 释放流水存在即认为已释放过：先查流水再动 Redis，避免重复回补
        if (stockLogRepository.findByOrderNumberAndType(orderNumber, StockLog.TYPE_RELEASE).isPresent()) {
            return;
        }

        // 同一订单并发释放：SETNX 只允许一个请求真正回补，避免余票被重复加回
        String releaseGuardKey = "release_" + orderNumber;
        if (!stockCacheRepository.tryAcquireDeductKey(releaseGuardKey, "release", DEDUCT_KEY_TTL)) {
            log.info("释放库存正在处理中，按幂等返回 orderNumber={}", orderNumber);
            return;
        }

        Optional<StockLog> deductLog = stockLogRepository.findByOrderNumberAndType(orderNumber, StockLog.TYPE_DEDUCT);
        boolean hasSeats = deductLog.isPresent()
                && !SeatApplicationService.isSeatModeNone(deductLog.get().seatMode())
                && !deductLog.get().seatInfo().isBlank();

        boolean redisReleased = false;
        try {
            long remainAfter;
            if (hasSeats) {
                remainAfter = seatApplicationService.releaseSeats(deductLog.get());
                redisReleased = remainAfter >= 0;
                if (!redisReleased) {
                    log.warn("释放座位时 Redis key 已过期，跳过缓存回补，等待对账兜底 orderNumber={}", orderNumber);
                }
                stockDbService.releaseAndLog(orderNumber, request.programId(), request.categoryId(),
                        request.quantity(), remainAfter, deductLog.get().seatMode(), deductLog.get().seatInfo());
            } else {
                remainAfter = stockCacheRepository.release(request.programId(), request.categoryId(), request.quantity());
                redisReleased = remainAfter >= 0;
                if (!redisReleased) {
                    log.warn("释放库存时余票 hash 不存在，跳过缓存回补，等待对账兜底 orderNumber={} programId={} categoryId={}",
                            orderNumber, request.programId(), request.categoryId());
                }
                stockDbService.releaseAndLog(orderNumber, request.programId(), request.categoryId(),
                        request.quantity(), remainAfter, SeatMode.NONE.name(), "");
            }
        } catch (DuplicateKeyException e) {
            if (redisReleased && !hasSeats) {
                rollbackReleasedStockQuietly(request);
            }
            log.info("释放库存流水已存在，按幂等返回 orderNumber={}", orderNumber);
        } catch (RuntimeException e) {
            if (redisReleased && !hasSeats) {
                rollbackReleasedStockQuietly(request);
            }
            if (e instanceof BusinessException businessException) {
                throw businessException;
            }
            log.error("库存释放失败 orderNumber={} programId={} categoryId={} quantity={}",
                    orderNumber, request.programId(), request.categoryId(), request.quantity(), e);
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "库存释放失败，请稍后重试");
        } finally {
            releaseDeductKeyQuietly(releaseGuardKey);
        }
    }

    /** 支付成功：订单服务在订单 1→3 之后调用，把锁定座位迁移为已售 */
    public void confirmSeats(String orderNumber) {
        seatApplicationService.confirmSeats(orderNumber);
    }

    /**
     * 首次扣减时从 DB 懒加载余票 hash；若 hash 存在但缺当前票档 field（新增票档后未重启缓存），补写后重试一次。
     */
    private long deductFromCache(Program program, StockDeductRequest request) {
        if (!stockCacheRepository.isInitialized(request.programId())) {
            initializeStock(program);
        }
        long remainAfter = stockCacheRepository.deduct(request.programId(), request.categoryId(), request.quantity());
        if (remainAfter == StockCacheRepository.RESULT_FIELD_MISSING) {
            initializeStock(program);
            remainAfter = stockCacheRepository.deduct(request.programId(), request.categoryId(), request.quantity());
        }
        return remainAfter;
    }

    private void initializeStock(Program program) {
        Map<Long, Integer> remainByCategory = ticketCategoryRepository.findByProgramId(program.id()).stream()
                .collect(Collectors.toMap(TicketCategory::id, TicketCategory::remainStock, (first, second) -> first));
        stockCacheRepository.initializeStock(program.id(), remainByCategory,
                stockDomainService.stockTtl(program.showTime()));
    }

    private TicketCategory loadCategory(Long programId, Long categoryId) {
        TicketCategory category = ticketCategoryRepository.findById(categoryId)
                .orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在"));
        if (!Objects.equals(category.programId(), programId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "票档不属于该节目");
        }
        return category;
    }

    /**
     * 重复扣减：按已落库流水返回原结果，但不直接返回 0 库存，避免调用方误判。
     */
    private StockDeductResult reuseDeductResult(StockDeductRequest request) {
        Optional<StockLog> existing = stockLogRepository.findByOrderNumberAndType(
                request.orderNumber(), StockLog.TYPE_DEDUCT);
        if (existing.isEmpty()) {
            throw new BusinessException(ResultCode.CONFLICT, "该订单的库存扣减正在处理中，请稍后重试");
        }
        StockLog stockLog = existing.get();
        if (!Objects.equals(stockLog.programId(), request.programId())
                || !Objects.equals(stockLog.categoryId(), request.categoryId())
                || !Objects.equals(stockLog.quantity(), request.quantity())) {
            throw new BusinessException(ResultCode.REPEAT_SUBMIT, "同一订单号的扣减参数与已记录流水不一致");
        }
        if (!SeatApplicationService.isSeatModeNone(request.seatMode())
                && !Objects.equals(stockLog.seatMode(), request.seatMode().name())) {
            throw new BusinessException(ResultCode.REPEAT_SUBMIT, "同一订单号的选座模式与已记录流水不一致");
        }
        BigDecimal unitPrice = ticketCategoryRepository.findById(stockLog.categoryId())
                .map(TicketCategory::price)
                .orElse(BigDecimal.ZERO);
        SeatMode seatMode = SeatApplicationService.isSeatModeNone(stockLog.seatMode())
                ? SeatMode.NONE : SeatMode.valueOf(stockLog.seatMode());
        List<SeatDTO> seats = seatApplicationService.loadSeatDTOs(
                stockLog.programId(), stockLog.categoryId(), stockLog.seatInfo());
        return new StockDeductResult(
                stockLog.orderNumber(),
                stockLog.categoryId(),
                unitPrice,
                unitPrice.multiply(BigDecimal.valueOf(stockLog.quantity())),
                stockLog.remainAfter(),
                seats,
                seatMode
        );
    }

    private void validateSeatRequest(StockDeductRequest request, SeatMode seatMode) {
        if (seatMode == SeatMode.NONE) {
            return;
        }
        if (seatMode == SeatMode.SPECIFIC) {
            if (request.seatNos() == null || request.seatNos().size() != request.quantity()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "选座数量与购票数量不一致");
            }
            if (request.seatNos().stream().distinct().count() != request.seatNos().size()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "座位号不能重复");
            }
        }
        if (seatMode == SeatMode.AUTO && (request.quantity() == null || request.quantity() < 1)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "自动配座数量必须大于 0");
        }
    }

    private String buildPayload(StockDeductRequest request, SeatMode seatMode) {
        String seats = request.seatNos() == null ? "" : String.join(",", request.seatNos());
        return request.programId() + ":" + request.categoryId() + ":" + request.quantity()
                + ":" + seatMode.name() + ":" + seats;
    }

    private void restoreQuietly(StockDeductRequest request) {
        try {
            stockCacheRepository.restore(request.programId(), request.categoryId(), request.quantity());
        } catch (RuntimeException e) {
            // 补偿失败不能掩盖原始异常，只记录待对账任务暴露差异
            log.error("回滚 Redis 余票失败，等待对账任务兜底 programId={} categoryId={} quantity={}",
                    request.programId(), request.categoryId(), request.quantity(), e);
        }
    }

    private void rollbackReleasedStockQuietly(StockReleaseRequest request) {
        try {
            long remain = stockCacheRepository.deduct(request.programId(), request.categoryId(), request.quantity());
            if (remain < 0) {
                log.error("回滚已释放的 Redis 余票失败（余票不足），等待对账任务兜底 programId={} categoryId={} quantity={}",
                        request.programId(), request.categoryId(), request.quantity());
            }
        } catch (RuntimeException e) {
            log.error("回滚已释放的 Redis 余票异常，等待对账任务兜底 programId={} categoryId={} quantity={}",
                    request.programId(), request.categoryId(), request.quantity(), e);
        }
    }

    private void releaseDeductKeyQuietly(String orderNumber) {
        try {
            stockCacheRepository.releaseDeductKey(orderNumber);
        } catch (RuntimeException e) {
            log.warn("删除预扣幂等 key 失败 orderNumber={}，等待 TTL 自然过期", orderNumber, e);
        }
    }
}
