package com.ticket.pay.infrastructure.channel;

import com.ticket.api.pay.enums.PayStatus;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.PaymentQueryResult;
import com.ticket.pay.domain.channel.RefundQueryResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.MockRefundMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MockPaymentChannelTest {

    @Test
    @DisplayName("Mock 查单按本地支付状态映射，退款查询返回渠道退款金额")
    void mapsQueryAndRefundQuery() {
        PayBill bill = new PayBill();
        bill.setOutOrderNo("P0001");
        bill.setOrderNumber("0001");
        bill.setAmount(new BigDecimal("100.00"));
        bill.setChannel("MOCK");
        bill.setTradeNumber("MOCK-T1");
        bill.setStatus(PayStatus.PAID);
        bill.setPayTime(LocalDateTime.of(2026, 12, 19, 10, 0));
        PayBillRepository repository = (PayBillRepository) Proxy.newProxyInstance(
                PayBillRepository.class.getClassLoader(),
                new Class<?>[]{PayBillRepository.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("findByOutOrderNo")) {
                        return Optional.of(bill);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        MockRefundMapper refunds = new MockRefundMapper() {
            @Override
            public void record(String orderNumber, String refundNumber, BigDecimal amount) {
            }

            @Override
            public Optional<BigDecimal> find(String orderNumber, String refundNumber) {
                return "R0001".equals(refundNumber)
                        ? Optional.of(new BigDecimal("30.00")) : Optional.empty();
            }
        };
        MockPaymentChannel channel = new MockPaymentChannel(repository, refunds);

        PaymentQueryResult query = channel.query(bill);
        RefundQueryResult refund = channel.queryRefundDetail(bill, "R0001");

        assertThat(query.status()).isEqualTo(PaymentQueryResult.Status.PAID);
        assertThat(query.tradeNumber()).isEqualTo("MOCK-T1");
        assertThat(query.amount()).isEqualByComparingTo("100.00");
        assertThat(refund.status()).isEqualTo(PaymentChannel.RefundQueryStatus.SUCCEEDED);
        assertThat(refund.amount()).isEqualByComparingTo("30.00");
        assertThat(channel.queryRefundDetail(bill, "R404").status())
                .isEqualTo(PaymentChannel.RefundQueryStatus.NOT_FOUND);
    }
}
