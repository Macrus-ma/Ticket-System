package com.ticket.trade.entity.ticket;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 风控规则定义。paramsJson 由规则引擎按 ruleType 解析，减少规则类型的列结构耦合。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_risk_rule")
public class RiskRule extends BasePO {

    private String ruleCode;
    private String ruleName;
    private String ruleType;
    private String paramsJson;
    private String action;
    @Builder.Default
    private Integer priority = 100;
    @Builder.Default
    private Boolean enabled = true;
    @Builder.Default
    private String description = "";
}
