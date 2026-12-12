package com.ticket.program.application;

import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.domain.model.StockLog;
import com.ticket.program.domain.repository.StockLogRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.time.LocalDateTime;

/**
 * 库存流水查询用例（对账内部接口专用）。
 * <p>
 * 单独成服务而不是塞进 ProgramQueryService：流水查询是内部对账的读模型，
 * 与面向用户的节目/票档查询没有复用关系，分开也避免 ProgramQueryService 依赖继续膨胀。
 * </p>
 */
@Service
public class StockLogQueryService {

    private final StockLogRepository stockLogRepository;

    public StockLogQueryService(StockLogRepository stockLogRepository) {
        this.stockLogRepository = stockLogRepository;
    }

    /**
     * 按订单号查询扣减/释放流水。查不到返回空列表而不是抛异常：
     * 对账要把“确实没有流水（缺扣减/缺释放）”作为一个正式结论，异常会丢失这个语义。
     */
    public List<StockLogDTO> listByOrderNumber(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单号不能为空");
        }
        return stockLogRepository.findByOrderNumber(orderNumber).stream()
                .map(this::toDTO)
                .toList();
    }

    public List<StockLogDTO> listUnreleased(LocalDateTime through, LocalDateTime afterTime, long afterId) {
        return stockLogRepository.findUnreleased(through, afterTime, afterId).stream().map(this::toDTO).toList();
    }

    private StockLogDTO toDTO(StockLog stockLog) {
        return new StockLogDTO(
                stockLog.orderNumber(),
                stockLog.programId(),
                stockLog.categoryId(),
                stockLog.quantity(),
                stockLog.type(),
                stockLog.seatMode(),
                stockLog.createTime(),
                stockLog.id()
        );
    }
}
