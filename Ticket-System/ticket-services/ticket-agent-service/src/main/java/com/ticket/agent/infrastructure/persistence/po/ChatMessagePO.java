package com.ticket.agent.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 会话消息表映射。content 为 MEDIUMTEXT，模型回答原样保存。
 */
@Getter
@Setter
@TableName("d_chat_history")
public class ChatMessagePO extends BasePO {

    private String chatId;

    private String role;

    private String content;

    private Integer tokenCount;
}
