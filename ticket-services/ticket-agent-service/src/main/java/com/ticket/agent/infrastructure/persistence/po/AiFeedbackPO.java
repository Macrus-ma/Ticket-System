package com.ticket.agent.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 用户反馈表映射。tool_trace 保存反馈时按 traceId 过滤出的工具/确认日志文本快照。
 */
@Getter
@Setter
@TableName("d_ai_feedback")
public class AiFeedbackPO extends BasePO {

    private String traceId;

    private String chatId;

    private Long userId;

    private Integer rating;

    private String knowledgeVersion;

    private String toolTrace;

    private String comment;
}
