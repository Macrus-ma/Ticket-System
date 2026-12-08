package com.ticket.agent.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.domain.repository.ChatMessageRepository;
import com.ticket.agent.infrastructure.persistence.mapper.ChatMessageMapper;
import com.ticket.agent.infrastructure.persistence.po.ChatMessagePO;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 消息仓储实现。listRecent 先按时间倒序取 N 条再翻转，保证返回给 Prompt 的顺序是时间正序。
 */
@Repository
public class ChatMessageRepositoryImpl implements ChatMessageRepository {

    private final ChatMessageMapper chatMessageMapper;

    public ChatMessageRepositoryImpl(ChatMessageMapper chatMessageMapper) {
        this.chatMessageMapper = chatMessageMapper;
    }

    @Override
    public void save(ChatMessage message) {
        ChatMessagePO po = new ChatMessagePO();
        po.setId(message.id());
        po.setChatId(message.chatId());
        po.setRole(message.role());
        po.setContent(message.content());
        po.setTokenCount(message.tokenCount() == null ? 0 : message.tokenCount());
        chatMessageMapper.insert(po);
    }

    @Override
    public List<ChatMessage> listByChatId(String chatId) {
        List<ChatMessagePO> rows = chatMessageMapper.selectList(new LambdaQueryWrapper<ChatMessagePO>()
                .eq(ChatMessagePO::getChatId, chatId)
                .orderByAsc(ChatMessagePO::getCreateTime, ChatMessagePO::getId));
        return rows.stream().map(this::toDomain).toList();
    }

    @Override
    public List<ChatMessage> listRecent(String chatId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<ChatMessagePO> rows = chatMessageMapper.selectList(new LambdaQueryWrapper<ChatMessagePO>()
                .eq(ChatMessagePO::getChatId, chatId)
                .orderByDesc(ChatMessagePO::getCreateTime, ChatMessagePO::getId)
                .last("LIMIT " + safeLimit));
        List<ChatMessagePO> ordered = new ArrayList<>(rows);
        Collections.reverse(ordered);
        return ordered.stream().map(this::toDomain).toList();
    }

    private ChatMessage toDomain(ChatMessagePO po) {
        return new ChatMessage(po.getId(), po.getChatId(), po.getRole(), po.getContent(), po.getTokenCount(),
                po.getCreateTime());
    }
}
