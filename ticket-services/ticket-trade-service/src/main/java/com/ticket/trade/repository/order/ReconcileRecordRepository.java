package com.ticket.trade.repository.order;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.order.ReconcileRecord;

import java.util.List;

/**
 * 对账结果仓储。
 * <p>
 * 只做「追加写 + 最近记录查询」：对账结果是对历史事实的快照，
 * 不允许更新已有记录，避免事后修改导致问题无法追溯。
 * </p>
 */
public interface ReconcileRecordRepository extends IService<ReconcileRecord> {

    /** 写入一条发现项；唯一键冲突（同订单同类型同批次）由实现方按幂等吞掉 */
    @Override
    boolean save(ReconcileRecord record);

    /** 按批次时间倒序查最近 N 条，供管理端排查 */
    List<ReconcileRecord> findRecent(int limit);
}
