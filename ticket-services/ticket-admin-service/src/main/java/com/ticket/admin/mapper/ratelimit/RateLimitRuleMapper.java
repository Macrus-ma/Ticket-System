package com.ticket.admin.mapper.ratelimit;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.admin.entity.po.ratelimit.RateLimitRulePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 限流规则表 Mapper。
 */
@Mapper
public interface RateLimitRuleMapper extends BaseMapper<RateLimitRulePO> {
}
