package com.ticket.notification.domain.repository;

import com.ticket.common.core.api.PageResult;
import com.ticket.notification.domain.model.NotificationDeadLetter;

import java.time.LocalDateTime;
import java.util.Optional;

public interface NotificationDeadLetterRepository {

    /** 同一 eventId 重复失败时覆盖错误信息并恢复为待处理；解析失败没有 eventId 时每次新增记录 */
    void upsert(NotificationDeadLetter deadLetter);

    Optional<NotificationDeadLetter> findById(Long id);

    PageResult<NotificationDeadLetter> page(int page, int size);

    /** 只有状态、尝试次数仍与读取时一致才标记已重放，避免覆盖消费端刚刚写入的新失败 */
    int markReplayed(Long id, int expectedAttempts, LocalDateTime replayedAt);

    long countPending();

    long countReplayedBefore(LocalDateTime cutoff);

    long deleteReplayedBefore(LocalDateTime cutoff);
}
