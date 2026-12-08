package com.ticket.user.domain.service;

/**
 * 购票人规则：单用户最多 10 个，防止实名信息被无限录入。
 */
public final class TicketUserPolicy {

    public static final int MAX_COUNT = 10;

    private TicketUserPolicy() {
    }

    public static boolean canAddMore(int currentCount) {
        return currentCount < MAX_COUNT;
    }
}
