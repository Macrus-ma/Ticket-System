package com.ticket.pay.infrastructure.channel;

import com.ticket.common.core.api.ResultCode;
import com.ticket.pay.domain.channel.PayCallbackRequest;
import com.ticket.pay.domain.channel.PayCreateResult;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 本地演示用支付渠道。
 * 回调校验时回查支付单金额，保证“回调金额 = 落库金额”，
 * 这样演示环境也能覆盖真实渠道的金额篡改风险。
 */
@Component
public class MockPaymentChannel implements PaymentChannel {

    public static final String CHANNEL_CODE = "MOCK";

    private final PayBillRepository payBillRepository;

    public MockPaymentChannel(PayBillRepository payBillRepository) {
        this.payBillRepository = payBillRepository;
    }

    @Override
    public String code() {
        return CHANNEL_CODE;
    }

    @Override
    public PayCreateResult create(PayBill bill) {
        return new PayCreateResult(bill.getOutOrderNo(), "mock://pay/" + bill.getOutOrderNo(), CHANNEL_CODE);
    }

    @Override
    public boolean verifyCallback(PayCallbackRequest request) {
        if (request == null || request.outOrderNo() == null || request.outOrderNo().isBlank()) {
            return false;
        }
        BigDecimal amount = request.amount();
        if (amount == null || amount.signum() <= 0) {
            return false;
        }
        PayBill bill = payBillRepository.findByOutOrderNo(request.outOrderNo());
        return bill != null && bill.getAmount() != null && bill.getAmount().compareTo(amount) == 0;
    }

    @Override
    public RefundResult refund(PayBill bill, BigDecimal amount) {
        if (bill == null || amount == null || amount.signum() <= 0) {
            return new RefundResult(false, "退款参数不合法");
        }
        return new RefundResult(true, "MOCK 渠道退款成功");
    }
}
