package com.ticket.trade.repository.impl.order;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.trade.entity.order.ReconcileRecord;
import com.ticket.trade.mapper.order.ReconcileRecordMapper;
import com.ticket.trade.repository.order.ReconcileRecordRepository;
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
public class ReconcileRecordRepositoryImpl
        extends ServiceImpl<ReconcileRecordMapper, ReconcileRecord>
        implements ReconcileRecordRepository {

    private static final int MAX_DETAIL_LENGTH = 500;

    @Override
    public boolean save(ReconcileRecord record) {
        record.setDetail(truncate(record.getDetail()));
        try {
            baseMapper.insert(record);
            return true;
        } catch (DuplicateKeyException e) {
            // 同订单同类型同批次已存在：保留先写入的结论，本次视为幂等成功但不回填 ID
            record.setId(null);
            return true;
        }
    }

    @Override
    public List<ReconcileRecord> findRecent(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return baseMapper.selectList(new LambdaQueryWrapper<ReconcileRecord>().
                orderByDesc(ReconcileRecord::getCheckedAt).
                orderByDesc(ReconcileRecord::getCreateTime).
                last("LIMIT " + safeLimit));
    }

    private String truncate(String detail) {
        if (detail == null) {
            return "";
        }
        return detail.length() <= MAX_DETAIL_LENGTH ? detail : detail.substring(0, MAX_DETAIL_LENGTH);
    }
}
