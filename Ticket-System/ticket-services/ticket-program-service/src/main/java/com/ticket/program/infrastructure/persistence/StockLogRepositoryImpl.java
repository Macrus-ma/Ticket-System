package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.domain.model.StockLog;
import com.ticket.program.domain.repository.StockLogRepository;
import com.ticket.program.infrastructure.persistence.mapper.StockLogMapper;
import com.ticket.program.infrastructure.persistence.po.StockLogPO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 库存流水仓储实现。依赖唯一索引 uk_order_type 兜底幂等。
 */
@Repository
public class StockLogRepositoryImpl implements StockLogRepository {

    private final StockLogMapper stockLogMapper;

    public StockLogRepositoryImpl(StockLogMapper stockLogMapper) {
        this.stockLogMapper = stockLogMapper;
    }

    @Override
    public Optional<StockLog> findByOrderNumberAndType(String orderNumber, int type) {
        LambdaQueryWrapper<StockLogPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(StockLogPO::getOrderNumber, orderNumber)
                .eq(StockLogPO::getType, type);
        return Optional.ofNullable(stockLogMapper.selectOne(wrapper)).map(this::toDomain);
    }

    @Override
    public List<StockLog> findByOrderNumber(String orderNumber) {
        return stockLogMapper.selectList(Wrappers.<StockLogPO>lambdaQuery()
                        .eq(StockLogPO::getOrderNumber, orderNumber)
                        .orderByAsc(StockLogPO::getCreateTime))
                .stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public void insert(StockLog stockLog) {
        StockLogPO po = new StockLogPO();
        po.setId(stockLog.id());
        po.setOrderNumber(stockLog.orderNumber());
        po.setProgramId(stockLog.programId());
        po.setCategoryId(stockLog.categoryId());
        po.setQuantity(stockLog.quantity());
        po.setType(stockLog.type());
        po.setRemainAfter(stockLog.remainAfter());
        po.setSeatMode(stockLog.seatMode());
        po.setSeatInfo(stockLog.seatInfo());
        stockLogMapper.insert(po);
    }

    private StockLog toDomain(StockLogPO po) {
        return new StockLog(
                po.getId(),
                po.getOrderNumber(),
                po.getProgramId(),
                po.getCategoryId(),
                po.getQuantity(),
                po.getType(),
                po.getRemainAfter(),
                po.getSeatMode(),
                po.getSeatInfo(),
                po.getCreateTime()
        );
    }
}
