package com.ticket.ticket.domain.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class TicketVerifyPolicyTest {

    private static final LocalDateTime SHOW_TIME = LocalDateTime.of(2026, 12, 30, 19, 30);

    @Test
    @DisplayName("开演前 2 小时至开演后 30 分钟可核销，窗口边界包含")
    void verifyWindowBoundaries() {
        assertThat(TicketVerifyPolicy.withinVerifyWindow(SHOW_TIME, SHOW_TIME.minusHours(2), 120, 30)).isTrue();
        assertThat(TicketVerifyPolicy.withinVerifyWindow(SHOW_TIME, SHOW_TIME.plusMinutes(30), 120, 30)).isTrue();
        assertThat(TicketVerifyPolicy.withinVerifyWindow(SHOW_TIME,
                SHOW_TIME.minusHours(2).minusSeconds(1), 120, 30)).isFalse();
        assertThat(TicketVerifyPolicy.withinVerifyWindow(SHOW_TIME,
                SHOW_TIME.plusMinutes(30).plusSeconds(1), 120, 30)).isFalse();
    }

    @Test
    @DisplayName("撤销必须在开演前且核销后 30 分钟内")
    void revokeWindow() {
        LocalDateTime verifiedAt = SHOW_TIME.minusHours(1);
        assertThat(TicketVerifyPolicy.canRevoke(SHOW_TIME, verifiedAt,
                verifiedAt.plusMinutes(30), 30)).isTrue();
        assertThat(TicketVerifyPolicy.canRevoke(SHOW_TIME, verifiedAt,
                verifiedAt.plusMinutes(30).plusSeconds(1), 30)).isFalse();
        assertThat(TicketVerifyPolicy.canRevoke(SHOW_TIME, SHOW_TIME.minusMinutes(10),
                SHOW_TIME, 30)).isFalse();
        assertThat(TicketVerifyPolicy.canRevoke(SHOW_TIME, SHOW_TIME.plusMinutes(5),
                SHOW_TIME.plusMinutes(6), 30)).isFalse();
    }
}
