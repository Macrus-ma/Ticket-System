package com.ticket.order.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.domain.model.ReconcileRecord;
import com.ticket.order.domain.repository.ReconcileRecordRepository;
import com.ticket.order.infrastructure.persistence.converter.ReconcileRecordConverter;
import com.ticket.order.infrastructure.persistence.mapper.ReconcileRecordMapper;
import com.ticket.order.infrastructure.persistence.po.ReconcileRecordPO;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 对账结果仓储实现。
 * <p>
 * 重复扫描同一批次可能命中唯一键 uk_order_type_checked（例如管理端立即复扫），
 * 这里显式吞掉 DuplicateKeyException：对账是幂等读操作，重复写同一条结论不该让整轮扫描失败。
 * </p>
 */
@Repository
public class ReconcileRecordRepositoryImpl implements ReconcileRecordRepository {

    private final ReconcileRecordMapper reconcileRecordMapper;
    private final ReconcileRecordConverter reconcileRecordConverter;

    public ReconcileRecordRepositoryImpl(ReconcileRecordMapper reconcileRecordMapper, ReconcileRecordConverter reconcileRecordConverter) {
        this.reconcileRecordMapper = reconcileRecordMapper;
        this.reconcileRecordConverter = reconcileRecordConverter;
    }

    @Override
    public void save(ReconcileRecord record) {
        ReconcileRecordPO po = reconcileRecordConverter.toPO(record);
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        try {
            reconcileRecordMapper.insert(po);
            record.setId(po.getId());
        } catch (DuplicateKeyException e) {
            // 同订单同类型同批次已存在：保留先写入的结论，本次视为幂等成功但不回填 ID
            record.setId(null);
        }
    }

    @Override
    public List<ReconcileRecord> findRecent(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return reconcileRecordMapper.selectList(new LambdaQueryWrapper<ReconcileRecordPO>().
                        orderByDesc(ReconcileRecordPO::getCheckedAt).
                        orderByDesc(ReconcileRecordPO::getCreateTime).
                        last("LIMIT " + safeLimit)).
                stream().
                map(reconcileRecordConverter::toDomain).
                toList();
    }
}
