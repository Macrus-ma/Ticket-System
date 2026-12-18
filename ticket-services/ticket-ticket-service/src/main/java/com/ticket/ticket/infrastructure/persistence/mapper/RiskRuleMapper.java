package com.ticket.ticket.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.ticket.infrastructure.persistence.po.RiskRulePO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface RiskRuleMapper extends BaseMapper<RiskRulePO> {

    /** 规则编码有唯一约束，删除必须物理删除，否则同名规则永远无法重新创建 */
    @Delete("DELETE FROM d_risk_rule WHERE id = #{id}")
    int physicalDelete(@Param("id") Long id);
}
