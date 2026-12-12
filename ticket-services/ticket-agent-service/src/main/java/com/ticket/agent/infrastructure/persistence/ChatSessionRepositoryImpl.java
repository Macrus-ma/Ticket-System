package com.ticket.agent.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.domain.model.ChatSession;
import com.ticket.agent.domain.model.ConversationStat;
import com.ticket.agent.domain.repository.ChatSessionRepository;
import com.ticket.agent.infrastructure.persistence.converter.ChatSessionConverter;
import com.ticket.agent.infrastructure.persistence.mapper.ChatSessionMapper;
import com.ticket.agent.infrastructure.persistence.mapper.ConversationStatRow;
import com.ticket.agent.infrastructure.persistence.po.ChatSessionPO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 会话仓储实现：PO 与领域模型在此转换，领域层不感知 MyBatis。
 */
@Repository
public class ChatSessionRepositoryImpl implements ChatSessionRepository {

    private final ChatSessionMapper chatSessionMapper;
    private final ChatSessionConverter chatSessionConverter;

    public ChatSessionRepositoryImpl(ChatSessionMapper chatSessionMapper, ChatSessionConverter chatSessionConverter) {
        this.chatSessionMapper = chatSessionMapper;
        this.chatSessionConverter = chatSessionConverter;
    }

    @Override
    public void save(ChatSession session) {
        ChatSessionPO po = chatSessionConverter.toPO(session);
        chatSessionMapper.insert(po);
    }

    @Override
    public Optional<ChatSession> findByChatId(String chatId) {
        ChatSessionPO po = chatSessionMapper.selectOne(new LambdaQueryWrapper<ChatSessionPO>()
                .eq(ChatSessionPO::getChatId, chatId));
        // selectOne 未命中返回 null，用 Optional 把「不存在」变成类型化结果，避免调用方判 null
        return Optional.ofNullable(chatSessionConverter.toDomain(po));
    }

    @Override
    public List<ChatSession> listByUser(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<ChatSessionPO> rows = chatSessionMapper.selectList(new LambdaQueryWrapper<ChatSessionPO>()
                .eq(ChatSessionPO::getUserId, userId)
                .orderByDesc(ChatSessionPO::getCreateTime)
                .last("LIMIT " + safeLimit));
        return rows.stream().map(chatSessionConverter::toDomain).toList();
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

    private ConversationStat toStat(ConversationStatRow row) {
        return new ConversationStat(row.getChatId(), row.getType(), row.getTitle(),
                Objects.requireNonNullElse(row.getMessageCount(), 0L), row.getLastTime());
    }
}
