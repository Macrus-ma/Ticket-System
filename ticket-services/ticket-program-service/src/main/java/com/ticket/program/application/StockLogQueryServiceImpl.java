package com.ticket.program.application;

import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.program.application.converter.ProgramReadConverter;
import com.ticket.program.domain.repository.StockLogRepository;
import com.ticket.program.application.StockLogQueryService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 库存流水查询用例（对账内部接口专用）。
 * <p>
 * 单独成服务而不是塞进 ProgramQueryService：流水查询是内部对账的读模型，
 * 与面向用户的节目/票档查询没有复用关系，分开也避免 ProgramQueryService 依赖继续膨胀。
 * </p>
 */
@Service
public class StockLogQueryServiceImpl implements StockLogQueryService {

    private final StockLogRepository stockLogRepository;
    private final ProgramReadConverter converter;

    public StockLogQueryServiceImpl(StockLogRepository stockLogRepository, ProgramReadConverter converter) {
        this.stockLogRepository = stockLogRepository;
        this.converter = converter;
    }

    /**
     * 按订单号查询扣减/释放流水。查不到返回空列表而不是抛异常：
     * 对账要把“确实没有流水（缺扣减/缺释放）”作为一个正式结论，异常会丢失这个语义。
     * orderNumber 非空由入口（StockLogInternalController）的 @NotBlank 保证，这里不重复判空。
     */
    @Override
    public List<StockLogDTO> listByOrderNumber(String orderNumber) {
        return stockLogRepository.findByOrderNumber(orderNumber).stream().
                map(converter::toDTO).
                toList();
    }

    @Override
    public List<StockLogDTO> listUnreleased(LocalDateTime through, LocalDateTime afterTime, long afterId) {
        return stockLogRepository.findUnreleased(through, afterTime, afterId).stream().
                map(converter::toDTO).
                toList();
    }
}
