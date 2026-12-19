package com.ticket.notification.interfaces.assembler;

import com.ticket.notification.domain.model.NotificationDeadLetter;
import com.ticket.notification.interfaces.dto.NotificationDeadLetterResponse;

/**
 * 死信领域模型到接口响应的转换。
 */
public final class NotificationDeadLetterAssembler {

    private NotificationDeadLetterAssembler() {
    }

    public static NotificationDeadLetterResponse toResponse(NotificationDeadLetter deadLetter) {
        return new NotificationDeadLetterResponse(
                deadLetter.id(),
                deadLetter.eventId(),
                deadLetter.eventType(),
                deadLetter.orderNumber(),
                deadLetter.userId(),
                deadLetter.errorMessage(),
                deadLetter.attempts(),
                deadLetter.status(),
                deadLetter.replayCount(),
                deadLetter.lastReplayedAt(),
                deadLetter.createTime());
    }
}
