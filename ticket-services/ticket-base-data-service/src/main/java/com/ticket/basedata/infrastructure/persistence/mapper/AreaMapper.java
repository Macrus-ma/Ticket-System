package com.ticket.basedata.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.basedata.infrastructure.persistence.po.AreaPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 地区表 Mapper。显式 @Mapper，避免跨服务误扫。
 */
@Mapper
public interface AreaMapper extends BaseMapper<AreaPO> {
}
