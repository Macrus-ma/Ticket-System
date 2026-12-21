package com.ticket.pay.repository.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.pay.entity.ChannelReconcileBatch;
import com.ticket.pay.mapper.ChannelReconcileBatchMapper;
import com.ticket.pay.repository.ChannelReconcileBatchRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class ChannelReconcileBatchRepositoryImpl
        extends ServiceImpl<ChannelReconcileBatchMapper, ChannelReconcileBatch>
        implements ChannelReconcileBatchRepository {

    @Override
    public Optional<ChannelReconcileBatch> findBatchByNo(String batchNo) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<ChannelReconcileBatch>lambdaQuery().
                eq(ChannelReconcileBatch::getBatchNo, batchNo)));
    }

    @Override
    public List<ChannelReconcileBatch> findRecentBatches(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return baseMapper.selectList(Wrappers.<ChannelReconcileBatch>lambdaQuery().
                orderByDesc(ChannelReconcileBatch::getCreateTime, ChannelReconcileBatch::getId).
                last("LIMIT " + safeLimit));
    }
}
