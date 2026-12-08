package com.ticket.agent.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 会话表映射。chat_id 为业务唯一键，前端只感知它。
 */
@Getter
@Setter
@TableName("d_chat_session")
public class ChatSessionPO extends BasePO {

    private String chatId;

    private Long userId;

    private String type;

    private String title;
}
