package com.ticket.agent.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * AI 调用链路表映射。success 用 1/0 表示，便于 SQL 直接求和算成功率。
 */
@Getter
@Setter
@TableName("d_ai_trace")
public class AiTracePO extends BasePO {

    private String traceId;

    private String conversationId;

    private Long userId;

    private String model;

    private String requestType;

    private Integer promptTokens;

    private Integer completionTokens;

    private Integer totalTokens;

    private Integer latencyMs;

    private BigDecimal estimatedCost;

    private Integer success;

    private String errorMessage;
}
