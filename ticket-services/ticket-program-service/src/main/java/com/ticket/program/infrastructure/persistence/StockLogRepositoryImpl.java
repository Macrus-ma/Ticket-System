package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.domain.model.StockLog;
import com.ticket.program.domain.repository.StockLogRepository;
import com.ticket.program.infrastructure.persistence.converter.StockLogConverter;
import com.ticket.program.infrastructure.persistence.mapper.StockLogMapper;
import com.ticket.program.infrastructure.persistence.po.StockLogPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 库存流水仓储实现。依赖唯一索引 uk_order_type 兜底幂等。
 */
@Repository
public class StockLogRepositoryImpl implements StockLogRepository {

    private final StockLogMapper stockLogMapper;
    private final StockLogConverter stockLogConverter;

    public StockLogRepositoryImpl(StockLogMapper stockLogMapper, StockLogConverter stockLogConverter) {
        this.stockLogMapper = stockLogMapper;
        this.stockLogConverter = stockLogConverter;
    }

    @Override
    public Optional<StockLog> findByOperationId(String operationId) {
        return Optional.ofNullable(stockLogMapper.selectOne(Wrappers.<StockLogPO>lambdaQuery().
                eq(StockLogPO::getOperationId, operationId))).
                map(stockLogConverter::toDomain);
    }

    @Override
    public List<StockLog> findByOperationIds(Collection<String> operationIds) {
        return toDomainList(stockLogMapper.selectList(Wrappers.<StockLogPO>lambdaQuery().
                in(StockLogPO::getOperationId, operationIds)));
    }

    @Override
    public List<StockLog> findByOrderNumber(String orderNumber) {
        LambdaQueryWrapper<StockLogPO> query = queryByOrderNumber(orderNumber).
                orderByAsc(StockLogPO::getCreateTime);
        return toDomainList(stockLogMapper.selectList(query));
    }

    @Override
    public List<StockLog> findUnreleased(LocalDateTime through, LocalDateTime afterTime, long afterId) {
        return toDomainList(stockLogMapper.findUnreleased(through, afterTime, afterId));
    }

    @Override
    public void insert(StockLog stockLog) {
        stockLogMapper.insert(stockLogConverter.toPO(stockLog));
    }

    @Override
    public void insertAll(List<StockLog> stockLogs) {
        if (stockLogs.isEmpty()) {
            return;
        }
        stockLogMapper.insertBatch(stockLogs.stream().map(stockLogConverter::toPO).toList());
    }

    private LambdaQueryWrapper<StockLogPO> queryByOrderNumber(String orderNumber) {
        return Wrappers.<StockLogPO>lambdaQuery().
                eq(StockLogPO::getOrderNumber, orderNumber);
    }

    private List<StockLog> toDomainList(List<StockLogPO> rows) {
        return rows.stream().
                map(stockLogConverter::toDomain).
                toList();
    }
}
