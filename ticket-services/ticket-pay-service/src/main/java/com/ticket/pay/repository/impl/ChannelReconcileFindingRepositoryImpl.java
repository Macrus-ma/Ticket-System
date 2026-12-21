package com.ticket.pay.repository.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.pay.entity.ChannelReconcileFinding;
import com.ticket.pay.mapper.ChannelReconcileFindingMapper;
import com.ticket.pay.repository.ChannelReconcileFindingRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class ChannelReconcileFindingRepositoryImpl
        extends ServiceImpl<ChannelReconcileFindingMapper, ChannelReconcileFinding>
        implements ChannelReconcileFindingRepository {

    @Override
    public List<ChannelReconcileFinding> findFindings(String batchNo, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 2000));
        return baseMapper.selectList(Wrappers.<ChannelReconcileFinding>lambdaQuery().
                eq(ChannelReconcileFinding::getBatchNo, batchNo).
                orderByAsc(ChannelReconcileFinding::getId).
                last("LIMIT " + safeLimit));
    }
}
