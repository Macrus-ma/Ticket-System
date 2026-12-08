package com.ticket.agent.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.agent.infrastructure.persistence.po.ChatSessionPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 会话 Mapper。会话维度统计需要 join 消息表，用一条聚合 SQL 避免 N+1 查询。
 */
@Mapper
public interface ChatSessionMapper extends BaseMapper<ChatSessionPO> {

    @Select("""
            SELECT s.chat_id            AS chatId,
                   s.type               AS type,
                   s.title              AS title,
                   COUNT(h.id)          AS messageCount,
                   MAX(h.create_time)   AS lastTime
            FROM d_chat_session s
            LEFT JOIN d_chat_history h ON h.chat_id = s.chat_id AND h.deleted = 0
            WHERE s.deleted = 0
            GROUP BY s.chat_id, s.type, s.title
            ORDER BY lastTime DESC
            LIMIT #{limit}
            """)
    List<ConversationStatRow> selectConversationStats(@Param("limit") int limit);
}
