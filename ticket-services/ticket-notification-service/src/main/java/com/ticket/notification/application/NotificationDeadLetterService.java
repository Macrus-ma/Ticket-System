package com.ticket.notification.application;

import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.notification.application.port.NotificationReplayPublisher;
import com.ticket.notification.domain.model.NotificationDeadLetter;
import com.ticket.notification.domain.model.NotificationDeadLetterStatus;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditResult;
import com.ticket.notification.domain.model.NotificationAuditTargetType;
import com.ticket.notification.domain.repository.NotificationDeadLetterRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 消费死信落库、分页查询与管理端重放。
 * 重放先把原始消息重新发布到主队列，再按读取时的 attempts 条件标记已重放；
 * 如果消费端在重放期间再次失败，条件更新会失败，记录保持待处理，不被误标为已恢复。
 */
@Service
@RequiredArgsConstructor
public class NotificationDeadLetterService {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeadLetterService.class);

    private static final int MAX_PAGE_SIZE = 100;

    private static final int MAX_ERROR_LENGTH = 500;

    private final NotificationDeadLetterRepository deadLetters;
    private final NotificationReplayPublisher replayPublisher;
    private final NotificationAuditService auditService;

    @Transactional(rollbackFor = Exception.class)
    public void record(NotificationEvent event, String messageJson, String errorMessage, int attempts) {
        deadLetters.upsert(new NotificationDeadLetter(
                null,
                event.eventId(),
                event.type() == null ? null : event.type().name(),
                event.orderNumber(),
                event.userId(),
                messageJson,
                errorMessage(errorMessage),
                attempts,
                NotificationDeadLetterStatus.PENDING,
                0,
                null,
                LocalDateTime.now()));
    }

    @Transactional(rollbackFor = Exception.class)
    public void recordUnparseable(String messageJson, String errorMessage, int attempts) {
        deadLetters.upsert(new NotificationDeadLetter(
                null,
                null,
                null,
                null,
                null,
                messageJson,
                errorMessage(errorMessage),
                attempts,
                NotificationDeadLetterStatus.PENDING,
                0,
                null,
                LocalDateTime.now()));
    }

    @Transactional(readOnly = true)
    public PageResult<NotificationDeadLetter> page(int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return deadLetters.page(safePage, safeSize);
    }

    @Transactional(rollbackFor = Exception.class)
    public void replay(Long id, Long operatorId) {
        String targetId = String.valueOf(id);
        String beforeState = null;
        try {
            NotificationDeadLetter deadLetter = deadLetters.findById(id).
                    orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "死信记录不存在"));
            beforeState = deadLetter.status().name();
            if (deadLetter.status() != NotificationDeadLetterStatus.PENDING) {
                throw new BusinessException(ResultCode.CONFLICT, "该死信已重放，无需重复操作");
            }
            String messageId = deadLetter.eventId() == null || deadLetter.eventId().isBlank()
                    ? "replay-" + id : deadLetter.eventId();
            replayPublisher.publish(messageId, deadLetter.messageJson());
            boolean marked = deadLetters.markReplayed(id, deadLetter.attempts(), LocalDateTime.now()) > 0;
            String afterState = marked ? NotificationDeadLetterStatus.REPLAYED.name()
                    : deadLetters.findById(id).map(record -> record.status().name()).orElse(beforeState);
            if (!marked) {
                // 消息已发出、消费端可能正好再次失败并重置了记录；保留消费端的失败状态，不覆盖
                log.warn("死信重放已发布，但记录状态已被消费端更新 id={} eventId={}", id, deadLetter.eventId());
            }
            auditService.recordSuccess(NotificationAuditAction.DEAD_LETTER_REPLAY,
                    NotificationAuditTargetType.DEAD_LETTER, targetId, operatorId,
                    beforeState, afterState, "messageId=" + messageId + "，消息已重新入队");
        } catch (BusinessException e) {
            recordAuditFailure(targetId, operatorId, beforeState, e.getMessage(), NotificationAuditResult.REJECTED);
            throw e;
        } catch (RuntimeException e) {
            recordAuditFailure(targetId, operatorId, beforeState, e.getMessage(), NotificationAuditResult.FAILED);
            throw e;
        }
    }

    private void recordAuditFailure(String targetId, Long operatorId, String beforeState, String detail,
                                    NotificationAuditResult result) {
        try {
            auditService.recordFailure(NotificationAuditAction.DEAD_LETTER_REPLAY,
                    NotificationAuditTargetType.DEAD_LETTER, targetId, operatorId,
                    beforeState, beforeState, result, detail);
        } catch (RuntimeException auditError) {
            log.error("记录死信重放审计失败 targetId={} operatorId={}", targetId, operatorId, auditError);
        }
    }

    private String errorMessage(String errorMessage) {
        String message = errorMessage == null || errorMessage.isBlank() ? "未知错误" : errorMessage;
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
