package com.ticket.program.application;

import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.domain.model.StockLog;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.SeatRepository;
import com.ticket.program.domain.repository.StockLogRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 库存/座位的数据库事务边界：Redis 扣减/回补成功后，用带条件的 CAS SQL 与流水表在同一事务内同步。
 * 单独成 Bean 是为了让 @Transactional 走 Spring 代理（同类内部调用不会开启事务）。
 */
@Service
public class StockDbService {

    private final TicketCategoryRepository ticketCategoryRepository;
    private final StockLogRepository stockLogRepository;
    private final SeatRepository seatRepository;

    public StockDbService(TicketCategoryRepository ticketCategoryRepository,
                          StockLogRepository stockLogRepository,
                          SeatRepository seatRepository) {
        this.ticketCategoryRepository = ticketCategoryRepository;
        this.stockLogRepository = stockLogRepository;
        this.seatRepository = seatRepository;
    }

    @Transactional
    public StockDeductResult deductAndLog(String orderNumber, Long programId, Long categoryId,
                                          int quantity, long redisRemainAfter, BigDecimal unitPrice,
                                          List<String> seatNos, List<SeatDTO> seats, SeatMode seatMode) {
        int affected = ticketCategoryRepository.deductStock(categoryId, quantity);
        if (affected == 0) {
            // Redis 有余票但 DB 余量不足，说明两者已漂移：回滚由调用方负责，对账任务会告警
            throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH, "余票不足，请稍后重试");
        }
        if (seatNos != null && !seatNos.isEmpty()) {
            int locked = seatRepository.lockSeats(programId, seatNos, orderNumber);
            if (locked != seatNos.size()) {
                // 事务回滚，Redis 侧由调用方补偿；提示用户重新选座，避免锁定部分座位
                throw new BusinessException(ResultCode.CONFLICT, "所选座位已被占用，请刷新后重新选座");
            }
        }
        int remainAfter = (int) Math.max(redisRemainAfter, 0L);
        stockLogRepository.insert(new StockLog(
                SnowflakeIdGenerator.getInstance().nextId(),
                orderNumber,
                programId,
                categoryId,
                quantity,
                StockLog.TYPE_DEDUCT,
                remainAfter,
                seatMode == null ? SeatMode.NONE.name() : seatMode.name(),
                seatNos == null ? "" : String.join(",", seatNos),
                null
        ));
        BigDecimal totalAmount = unitPrice.multiply(BigDecimal.valueOf(quantity));
        return new StockDeductResult(orderNumber, categoryId, unitPrice, totalAmount, remainAfter,
                seats, seatMode == null ? SeatMode.NONE : seatMode);
    }

    @Transactional
    public void releaseAndLog(String orderNumber, Long programId, Long categoryId,
                              int quantity, long redisRemainAfter, String seatMode, String seatInfo) {
        int affected = ticketCategoryRepository.increaseStock(categoryId, quantity);
        if (affected == 0) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "票档不存在，无法释放库存");
        }
        if (seatInfo != null && !seatInfo.isBlank()) {
            seatRepository.releaseSeats(orderNumber);
        }
        // Redis key 已过期时无法取到实时余量，落库时以数据库更新后的余量为准
        int remainAfter = redisRemainAfter >= 0
                ? (int) redisRemainAfter
                : ticketCategoryRepository.findById(categoryId)
                        .map(TicketCategory::remainStock)
                        .orElse(0);
        stockLogRepository.insert(new StockLog(
                SnowflakeIdGenerator.getInstance().nextId(),
                orderNumber,
                programId,
                categoryId,
                quantity,
                StockLog.TYPE_RELEASE,
                remainAfter,
                seatMode == null ? SeatMode.NONE.name() : seatMode,
                seatInfo == null ? "" : seatInfo,
                null
        ));
    }
}
