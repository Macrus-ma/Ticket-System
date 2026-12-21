package com.ticket.notification.converter;

import com.ticket.notification.entity.NotificationDeadLetter;
import com.ticket.notification.vo.NotificationDeadLetterResponse;

/**
 * 死信领域模型到接口响应的转换。
 */
public final class NotificationDeadLetterAssembler {

    private NotificationDeadLetterAssembler() {
    }

    public static NotificationDeadLetterResponse toResponse(NotificationDeadLetter deadLetter) {
        return new NotificationDeadLetterResponse(
                deadLetter.getId(),
                deadLetter.getEventId(),
                deadLetter.getEventType(),
                deadLetter.getOrderNumber(),
                deadLetter.getUserId(),
                deadLetter.getErrorMessage(),
                deadLetter.getAttempts(),
                deadLetter.getStatus(),
                deadLetter.getReplayCount(),
                deadLetter.getLastReplayedAt(),
                deadLetter.getCreateTime());
    }
}
