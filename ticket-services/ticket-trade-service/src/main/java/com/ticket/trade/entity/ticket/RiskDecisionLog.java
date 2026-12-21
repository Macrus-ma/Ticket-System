package com.ticket.trade.entity.ticket;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 风控决策审计记录，拒绝/挑战/放行都落库，供事后追溯与规则调参。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_risk_decision")
public class RiskDecisionLog {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String orderNumber;
    private Long userId;
    private String decision;
    private String ruleHits;
    private String clientIp;
    private String deviceHash;
    @Builder.Default
    private boolean captchaVerified = false;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();
}
