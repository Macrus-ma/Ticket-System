package com.ticket.program.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.infrastructure.persistence.po.ProgramShowTimePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 演出场次 Mapper。
 */
@Mapper
public interface ProgramShowTimeMapper extends BaseMapper<ProgramShowTimePO> {
}
