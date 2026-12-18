package com.ticket.agent.infrastructure.persistence.mapper;

import lombok.Data;

/**
 * 会话统计查询行。字段名与 SQL 别名一致，交给 MyBatis 自动映射。
 */
@Data
public class ConversationStatRow {

    private String chatId;

    private String type;

    private String title;

    private Long messageCount;

    private java.time.LocalDateTime lastTime;
}
