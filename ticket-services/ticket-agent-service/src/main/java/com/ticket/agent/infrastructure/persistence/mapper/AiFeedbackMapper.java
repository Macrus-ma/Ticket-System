package com.ticket.agent.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.agent.infrastructure.persistence.po.AiFeedbackPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户反馈 Mapper，查询条件统一用 BaseMapper 的条件包装器表达。
 */
@Mapper
public interface AiFeedbackMapper extends BaseMapper<AiFeedbackPO> {
}
