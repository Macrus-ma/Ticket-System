package com.ticket.agent.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.domain.model.ChatSession;
import com.ticket.agent.domain.model.ConversationStat;
import com.ticket.agent.domain.repository.ChatSessionRepository;
import com.ticket.agent.infrastructure.persistence.mapper.ChatSessionMapper;
import com.ticket.agent.infrastructure.persistence.mapper.ConversationStatRow;
import com.ticket.agent.infrastructure.persistence.po.ChatSessionPO;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 会话仓储实现：PO 与领域模型在此转换，领域层不感知 MyBatis。
 */
@Repository
public class ChatSessionRepositoryImpl implements ChatSessionRepository {

    private final ChatSessionMapper chatSessionMapper;

    public ChatSessionRepositoryImpl(ChatSessionMapper chatSessionMapper) {
        this.chatSessionMapper = chatSessionMapper;
    }

    @Override
    public void save(ChatSession session) {
        ChatSessionPO po = new ChatSessionPO();
        po.setId(session.id());
        po.setChatId(session.chatId());
        po.setUserId(session.userId());
        po.setType(session.type());
        po.setTitle(session.title());
        chatSessionMapper.insert(po);
    }

    @Override
    public ChatSession findByChatId(String chatId) {
        ChatSessionPO po = chatSessionMapper.selectOne(new LambdaQueryWrapper<ChatSessionPO>()
                .eq(ChatSessionPO::getChatId, chatId));
        return po == null ? null : toDomain(po);
    }

    @Override
    public List<ChatSession> listByUser(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<ChatSessionPO> rows = chatSessionMapper.selectList(new LambdaQueryWrapper<ChatSessionPO>()
                .eq(ChatSessionPO::getUserId, userId)
                .orderByDesc(ChatSessionPO::getCreateTime)
                .last("LIMIT " + safeLimit));
        return rows.stream().map(this::toDomain).toList();
    }

    @Override
    public void deleteByChatId(String chatId) {
        // 逻辑删除由 @TableLogic 生效，历史消息保留便于审计
        chatSessionMapper.delete(new LambdaQueryWrapper<ChatSessionPO>()
                .eq(ChatSessionPO::getChatId, chatId));
    }

    @Override
    public List<ConversationStat> listConversationStats(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return chatSessionMapper.selectConversationStats(safeLimit).stream()
                .map(this::toStat)
                .toList();
    }

    private ChatSession toDomain(ChatSessionPO po) {
        return new ChatSession(po.getId(), po.getChatId(), po.getUserId(), po.getType(), po.getTitle(),
                po.getCreateTime(), po.getUpdateTime());
    }

    private ConversationStat toStat(ConversationStatRow row) {
        return new ConversationStat(row.getChatId(), row.getType(), row.getTitle(),
                row.getMessageCount() == null ? 0L : row.getMessageCount(), row.getLastTime());
    }
}
