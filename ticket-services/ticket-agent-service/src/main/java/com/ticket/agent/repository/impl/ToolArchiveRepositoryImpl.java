package com.ticket.agent.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.entity.ToolArchiveEntry;
import com.ticket.agent.entity.po.ToolArchivePO;
import com.ticket.agent.mapper.ToolArchiveMapper;
import com.ticket.agent.repository.ToolArchiveRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/** 工具结果归档仓储实现；MySQL 长期保存，调用方负责加密原文和 Redis 短期缓存。 */
@Repository
@RequiredArgsConstructor
public class ToolArchiveRepositoryImpl implements ToolArchiveRepository {

    private final ToolArchiveMapper toolArchiveMapper;

    @Override
    public void save(ToolArchiveEntry entry) {
        toolArchiveMapper.insert(toPO(entry));
    }

    @Override
    public Optional<ToolArchiveEntry> findByHandle(String handle) {
        ToolArchivePO po = toolArchiveMapper.selectOne(new LambdaQueryWrapper<ToolArchivePO>().
                eq(ToolArchivePO::getHandle, handle));
        return Optional.ofNullable(po).map(this::toDomain);
    }

    @Override
    public List<ToolArchiveEntry> findRecentByChat(Long userId, String chatId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<ToolArchivePO> rows = toolArchiveMapper.selectList(new LambdaQueryWrapper<ToolArchivePO>().
                eq(ToolArchivePO::getUserId, userId).
                eq(ToolArchivePO::getChatId, chatId).
                orderByDesc(ToolArchivePO::getCreateTime, ToolArchivePO::getId).
                last("LIMIT " + safeLimit));
        List<ToolArchivePO> ordered = new ArrayList<>(rows);
        Collections.reverse(ordered);
        return ordered.stream().map(this::toDomain).toList();
    }

    @Override
    public int deleteExpired(LocalDateTime now) {
        return toolArchiveMapper.delete(new LambdaQueryWrapper<ToolArchivePO>().
                lt(ToolArchivePO::getExpiresAt, now));
    }

    private ToolArchivePO toPO(ToolArchiveEntry entry) {
        ToolArchivePO po = new ToolArchivePO();
        po.setHandle(entry.handle());
        po.setUserId(entry.userId());
        po.setChatId(entry.chatId());
        po.setTraceId(entry.traceId());
        po.setAssistantType(entry.assistantType());
        po.setToolName(entry.toolName());
        po.setStatus(entry.status());
        po.setSummary(entry.summary());
        po.setMaskedPayload(entry.maskedPayload());
        po.setEncryptedRawPayload(entry.encryptedRawPayload());
        po.setExpiresAt(entry.expiresAt());
        return po;
    }

    private ToolArchiveEntry toDomain(ToolArchivePO po) {
        return new ToolArchiveEntry(po.getId(), po.getHandle(), po.getUserId(), po.getChatId(),
                po.getTraceId(), po.getAssistantType(), po.getToolName(), po.getStatus(),
                po.getSummary(), po.getMaskedPayload(), po.getEncryptedRawPayload(),
                po.getCreateTime(), po.getExpiresAt());
    }
}
