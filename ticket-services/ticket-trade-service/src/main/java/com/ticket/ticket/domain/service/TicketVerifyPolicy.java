package com.ticket.ticket.domain.service;

import java.time.LocalDateTime;

/**
 * 核销时间窗口纯规则：开演前 earlyMinutes 到开演后 lateMinutes 可核销；
 * 管理员撤销必须发生在开演前，且距离原核销不超过 revokeWindowMinutes。
 */
public final class TicketVerifyPolicy {

    private TicketVerifyPolicy() {
    }

    public static boolean withinVerifyWindow(LocalDateTime showTime, LocalDateTime now,
                                             int earlyMinutes, int lateMinutes) {
        if (showTime == null || now == null) {
            return false;
        }
        LocalDateTime start = showTime.minusMinutes(Math.max(earlyMinutes, 0));
        LocalDateTime end = showTime.plusMinutes(Math.max(lateMinutes, 0));
        return !now.isBefore(start) && !now.isAfter(end);
    }

    public static boolean canRevoke(LocalDateTime showTime, LocalDateTime verifiedAt, LocalDateTime now,
                                    int revokeWindowMinutes) {
        if (showTime == null || verifiedAt == null || now == null) {
            return false;
        }
        return now.isBefore(showTime)
                && !now.isAfter(verifiedAt.plusMinutes(Math.max(revokeWindowMinutes, 0)));
    }
}
