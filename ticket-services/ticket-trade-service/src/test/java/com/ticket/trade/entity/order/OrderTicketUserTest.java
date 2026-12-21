package com.ticket.trade.entity.order;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OrderTicketUserTest {

    @Test
    @DisplayName("订单购票人快照在构造、Builder 与数据库回读时都保留证件号脱敏")
    void masksIdNumberForAllCreationPaths() {
        String raw = "123456789";
        String masked = "123********6789";

        OrderTicketUser created = new OrderTicketUser(7L, "购票人", raw, "A-01", "A1");
        assertThat(created.getIdNumber()).isEqualTo(masked);
        assertThat(created.getSeatInfo()).isEqualTo("A-01");
        assertThat(created.getSeatNo()).isEqualTo("A1");

        OrderTicketUser built = OrderTicketUser.builder().
                ticketUserId(7L).
                name("购票人").
                idNumber(raw).
                seatInfo("A-01").
                seatNo("A1").
                build();
        assertThat(built.getIdNumber()).isEqualTo(masked);

        OrderTicketUser loaded = new OrderTicketUser();
        loaded.setIdNumber(masked);
        assertThat(loaded.getIdNumber()).isEqualTo(masked);
        loaded.setIdNumber(raw);
        assertThat(loaded.getIdNumber()).isEqualTo(masked);
    }

    @Test
    @DisplayName("短证件号与空证件号保持旧脱敏结果")
    void keepsLegacyMaskForShortOrNullIdNumber() {
        assertThat(new OrderTicketUser(1L, "甲", "1234567", "", "").getIdNumber()).isEqualTo("*******");
        assertThat(new OrderTicketUser(1L, "甲", null, "", "").getIdNumber()).isEmpty();
    }
}
