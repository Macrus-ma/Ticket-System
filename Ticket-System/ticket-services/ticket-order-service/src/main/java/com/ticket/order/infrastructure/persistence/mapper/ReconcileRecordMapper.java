package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.infrastructure.persistence.po.ReconcileRecordPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 对账结果 Mapper。逻辑删除列 deleted 由 BasePO + 全局配置自动处理。
 */
@Mapper
public interface ReconcileRecordMapper extends BaseMapper<ReconcileRecordPO> {
}
