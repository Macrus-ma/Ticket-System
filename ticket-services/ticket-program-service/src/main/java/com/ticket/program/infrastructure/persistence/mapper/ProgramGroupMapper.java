package com.ticket.program.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.infrastructure.persistence.po.ProgramGroupPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 节目分组 Mapper。
 */
@Mapper
public interface ProgramGroupMapper extends BaseMapper<ProgramGroupPO> {
}
