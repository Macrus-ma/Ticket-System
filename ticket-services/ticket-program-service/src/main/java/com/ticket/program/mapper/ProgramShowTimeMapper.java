package com.ticket.program.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.entity.po.ProgramShowTimePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 演出场次 Mapper。
 */
@Mapper
public interface ProgramShowTimeMapper extends BaseMapper<ProgramShowTimePO> {
}
