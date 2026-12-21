package com.ticket.trade.mapper.order;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.order.ReconcileRecord;
import org.apache.ibatis.annotations.Mapper;

/**
 * 对账结果 Mapper。逻辑删除列 deleted 由 BasePO + 全局配置自动处理。
 */
@Mapper
public interface ReconcileRecordMapper extends BaseMapper<ReconcileRecord> {
}
