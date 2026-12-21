package com.ticket.agent.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.converter.ChatMessageConverter;
import com.ticket.agent.entity.ChatMessage;
import com.ticket.agent.entity.po.ChatMessagePO;
import com.ticket.agent.mapper.ChatMessageMapper;
import com.ticket.agent.repository.ChatMessageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 消息仓储实现。listRecent 先按时间倒序取 N 条再翻转，保证返回给 Prompt 的顺序是时间正序。
 */
@Repository
@RequiredArgsConstructor
public class ChatMessageRepositoryImpl implements ChatMessageRepository {

    private final ChatMessageMapper chatMessageMapper;
    private final ChatMessageConverter chatMessageConverter;

    @Override
    public void save(ChatMessage message) {
        ChatMessagePO po = chatMessageConverter.toPO(message);
        chatMessageMapper.insert(po);
    }

    @Override
    public List<ChatMessage> listByChatId(String chatId) {
        List<ChatMessagePO> rows = chatMessageMapper.selectList(new LambdaQueryWrapper<ChatMessagePO>().
                eq(ChatMessagePO::getChatId, chatId).
                orderByAsc(ChatMessagePO::getCreateTime, ChatMessagePO::getId));
        return rows.stream().map(chatMessageConverter::toDomain).toList();
    }

    @Override
    public List<ChatMessage> listRecent(String chatId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<ChatMessagePO> rows = chatMessageMapper.selectList(new LambdaQueryWrapper<ChatMessagePO>().
                eq(ChatMessagePO::getChatId, chatId).
                orderByDesc(ChatMessagePO::getCreateTime, ChatMessagePO::getId).
                last("LIMIT " + safeLimit));
        List<ChatMessagePO> ordered = new ArrayList<>(rows);
        Collections.reverse(ordered);
        return ordered.stream().map(chatMessageConverter::toDomain).toList();
    }
}
