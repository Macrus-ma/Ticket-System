package com.ticket.pay.entity;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RefundBillTest {

    @Test
    void appliesLegacyDefaultsForNewRefundBill() {
        RefundBill bill = new RefundBill();

        assertThat(bill.getRefundScene()).isEqualTo(RefundBill.SCENE_LEGACY);
        assertThat(bill.getAggregateFlag()).isZero();
        assertThat(bill.isAggregate()).isFalse();
        assertThat(bill.isOrderSynchronized()).isFalse();
        assertThat(bill.getReason()).isEmpty();
        assertThat(bill.getNextAttemptAt()).isNotNull();
        assertThat(bill.getSuccessAmount()).isNull();
    }

    @Test
    void identifiesAggregateRequestByFlag() {
        RefundBill parent = new RefundBill();
        parent.setAggregateFlag(1);

        assertThat(parent.isAggregate()).isTrue();
    }
}
