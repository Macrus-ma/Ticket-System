package com.ticket.pay.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.pay.infrastructure.persistence.po.ChannelReconcileBatchPO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ChannelReconcileBatchMapper extends BaseMapper<ChannelReconcileBatchPO> {
}
