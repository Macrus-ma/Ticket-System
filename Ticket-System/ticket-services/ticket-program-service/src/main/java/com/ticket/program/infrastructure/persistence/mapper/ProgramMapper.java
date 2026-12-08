package com.ticket.program.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.infrastructure.persistence.po.ProgramPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 节目表 Mapper。
 */
@Mapper
public interface ProgramMapper extends BaseMapper<ProgramPO> {
}
