package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_risk_blacklist")
public class RiskBlacklistPO extends BasePO {

    private String subjectType;

    private String subjectValue;

    private String reason;

    private LocalDateTime expireAt;

    private Integer enabled;
}
