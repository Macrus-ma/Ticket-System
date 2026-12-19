package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_risk_decision")
public class RiskDecisionPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private String orderNumber;

    private Long userId;

    private String decision;

    private String ruleHits;

    private String clientIp;

    private String deviceHash;

    private Integer captchaVerified;

    private LocalDateTime createTime;
}
