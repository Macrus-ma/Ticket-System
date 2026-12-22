package com.ticket.agent.repository;

import com.ticket.agent.entity.ToolArchiveEntry;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 工具结果长期归档仓储，不向模型暴露加密原文。 */
public interface ToolArchiveRepository {

    void save(ToolArchiveEntry entry);

    Optional<ToolArchiveEntry> findByHandle(String handle);

    List<ToolArchiveEntry> findRecentByChat(Long userId, String chatId, int limit);

    int deleteExpired(LocalDateTime now);
}
