package com.ticket.order.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.domain.model.ReconcileRecord;
import com.ticket.order.domain.reconcile.ReconcileFindingType;
import com.ticket.order.domain.reconcile.ReconcileSeverity;
import com.ticket.order.domain.repository.ReconcileRecordRepository;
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

    /** detail 与 DDL 的 VARCHAR(500) 对齐，超长直接截断，避免整条记录写失败 */
    private static final int MAX_DETAIL_LENGTH = 500;

    private final ReconcileRecordMapper reconcileRecordMapper;

    public ReconcileRecordRepositoryImpl(ReconcileRecordMapper reconcileRecordMapper) {
        this.reconcileRecordMapper = reconcileRecordMapper;
    }

    @Override
    public void save(ReconcileRecord record) {
        ReconcileRecordPO po = new ReconcileRecordPO();
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        po.setOrderNumber(record.getOrderNumber());
        po.setType(record.getType() == null ? null : record.getType().name());
        po.setSeverity(record.getSeverity() == null ? null : record.getSeverity().name());
        po.setDetail(truncate(record.getDetail()));
        po.setCheckedAt(record.getCheckedAt());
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
        return reconcileRecordMapper.selectList(new LambdaQueryWrapper<ReconcileRecordPO>()
                        .orderByDesc(ReconcileRecordPO::getCheckedAt)
                        .orderByDesc(ReconcileRecordPO::getCreateTime)
                        .last("LIMIT " + safeLimit))
                .stream()
                .map(this::toDomain)
                .toList();
    }

    private ReconcileRecord toDomain(ReconcileRecordPO po) {
        ReconcileRecord record = new ReconcileRecord();
        record.setId(po.getId());
        record.setOrderNumber(po.getOrderNumber());
        record.setType(parseType(po.getType()));
        record.setSeverity(parseSeverity(po.getSeverity()));
        record.setDetail(po.getDetail());
        record.setCheckedAt(po.getCheckedAt());
        record.setCreateTime(po.getCreateTime());
        return record;
    }

    /** 历史脏数据里的未知类型不能被静默修正，解析失败退回 UNKNOWN 并保留原文语义由 detail 承载 */
    private ReconcileFindingType parseType(String type) {
        if (type == null) {
            return ReconcileFindingType.UNKNOWN;
        }
        try {
            return ReconcileFindingType.valueOf(type);
        } catch (IllegalArgumentException e) {
            return ReconcileFindingType.UNKNOWN;
        }
    }

    private ReconcileSeverity parseSeverity(String severity) {
        if (severity == null) {
            return ReconcileSeverity.WARN;
        }
        try {
            return ReconcileSeverity.valueOf(severity);
        } catch (IllegalArgumentException e) {
            return ReconcileSeverity.WARN;
        }
    }

    private String truncate(String detail) {
        if (detail == null) {
            return "";
        }
        return detail.length() <= MAX_DETAIL_LENGTH ? detail : detail.substring(0, MAX_DETAIL_LENGTH);
    }
}
