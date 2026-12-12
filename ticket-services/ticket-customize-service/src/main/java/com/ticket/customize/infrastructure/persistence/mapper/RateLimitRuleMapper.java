package com.ticket.customize.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.customize.infrastructure.persistence.po.RateLimitRulePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 限流规则表 Mapper。
 */
@Mapper
public interface RateLimitRuleMapper extends BaseMapper<RateLimitRulePO> {
}
