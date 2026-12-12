package com.ticket.program.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.infrastructure.persistence.po.ProgramCategoryPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 节目分类 Mapper。
 */
@Mapper
public interface ProgramCategoryMapper extends BaseMapper<ProgramCategoryPO> {
}
