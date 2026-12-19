package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("d_risk_rule")
public class RiskRulePO extends BasePO {

    private String ruleCode;

    private String ruleName;

    private String ruleType;

    private String paramsJson;

    private String action;

    private Integer priority;

    private Integer enabled;

    private String description;
}
