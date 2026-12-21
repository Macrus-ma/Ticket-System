package com.ticket.trade.mapper.ticket;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.ticket.RiskRule;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface RiskRuleMapper extends BaseMapper<RiskRule> {

    /** 规则编码有唯一约束，删除必须物理删除，否则同名规则永远无法重新创建 */
    @Delete("DELETE FROM d_risk_rule WHERE id = #{id}")
    int physicalDelete(@Param("id") Long id);
}
