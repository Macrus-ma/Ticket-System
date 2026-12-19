package com.ticket.pay.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.pay.domain.reconcile.ChannelReconcileBatch;
import com.ticket.pay.domain.reconcile.ChannelReconcileFinding;
import com.ticket.pay.domain.repository.ChannelReconcileRepository;
import com.ticket.pay.infrastructure.persistence.converter.ChannelReconcileBatchConverter;
import com.ticket.pay.infrastructure.persistence.converter.ChannelReconcileFindingConverter;
import com.ticket.pay.infrastructure.persistence.mapper.ChannelReconcileBatchMapper;
import com.ticket.pay.infrastructure.persistence.mapper.ChannelReconcileFindingMapper;
import com.ticket.pay.infrastructure.persistence.po.ChannelReconcileBatchPO;
import com.ticket.pay.infrastructure.persistence.po.ChannelReconcileFindingPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class ChannelReconcileRepositoryImpl implements ChannelReconcileRepository {

    private final ChannelReconcileBatchMapper batchMapper;
    private final ChannelReconcileFindingMapper findingMapper;
    private final ChannelReconcileBatchConverter batchConverter;
    private final ChannelReconcileFindingConverter findingConverter;

    @Override
    public void saveBatch(ChannelReconcileBatch batch) {
        ChannelReconcileBatchPO po = batchConverter.toPO(batch);
        if (po.getId() == null) {
            po.setId(SnowflakeIdGenerator.getInstance().nextId());
        }
        if (po.getCreateTime() == null) {
            po.setCreateTime(LocalDateTime.now());
        }
        batchMapper.insert(po);
        batch.setId(po.getId());
    }

    @Override
    public void updateBatch(ChannelReconcileBatch batch) {
        batchMapper.updateById(batchConverter.toPO(batch));
    }

    @Override
    public void insertFindings(List<ChannelReconcileFinding> findings) {
        for (ChannelReconcileFinding finding : findings) {
            ChannelReconcileFindingPO po = findingConverter.toPO(finding);
            if (po.getId() == null) {
                po.setId(SnowflakeIdGenerator.getInstance().nextId());
            }
            if (po.getCreateTime() == null) {
                po.setCreateTime(LocalDateTime.now());
            }
            findingMapper.insert(po);
        }
    }

    @Override
    public Optional<ChannelReconcileBatch> findBatchByNo(String batchNo) {
        return Optional.ofNullable(batchMapper.selectOne(Wrappers.<ChannelReconcileBatchPO>lambdaQuery().
                        eq(ChannelReconcileBatchPO::getBatchNo, batchNo))).
                map(batchConverter::toDomain);
    }

    @Override
    public List<ChannelReconcileBatch> findRecentBatches(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return batchMapper.selectList(Wrappers.<ChannelReconcileBatchPO>lambdaQuery().
                        orderByDesc(ChannelReconcileBatchPO::getCreateTime, ChannelReconcileBatchPO::getId).
                        last("LIMIT " + safeLimit)).stream().
                map(batchConverter::toDomain).
                toList();
    }

    @Override
    public List<ChannelReconcileFinding> findFindings(String batchNo, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 2000));
        return findingMapper.selectList(Wrappers.<ChannelReconcileFindingPO>lambdaQuery().
                        eq(ChannelReconcileFindingPO::getBatchNo, batchNo).
                        orderByAsc(ChannelReconcileFindingPO::getId).
                        last("LIMIT " + safeLimit)).stream().
                map(findingConverter::toDomain).
                toList();
    }
}
