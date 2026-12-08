package com.ticket.program.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.infrastructure.persistence.po.StockLogPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 库存流水 Mapper。
 */
@Mapper
public interface StockLogMapper extends BaseMapper<StockLogPO> {
}
