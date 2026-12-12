package com.ticket.pay.infrastructure.channel;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.domain.channel.PayCallbackRequest;
import com.ticket.pay.domain.channel.PayCreateResult;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 支付宝渠道占位实现。
 * 默认关闭（ticket.pay.alipay.enabled=false），避免未配置密钥时服务启动失败；
 * 真正接入时在这里补 RSA2 验签与 alipay SDK 调用，不影响其他代码。
 */
@Component
@ConditionalOnProperty(prefix = "ticket.pay.alipay", name = "enabled", havingValue = "true")
public class AlipayPaymentChannel implements PaymentChannel {

    public static final String CHANNEL_CODE = "ALIPAY";

    @Override
    public String code() {
        return CHANNEL_CODE;
    }

    @Override
    public PayCreateResult create(PayBill bill) {
        throw new BusinessException(ResultCode.PAY_FAILED, "支付宝渠道尚未接入，请使用 MOCK 渠道完成演示支付");
    }

    @Override
    public boolean verifyCallback(PayCallbackRequest request) {
        // 未接入真实支付宝 SDK，无法验签，一律拒绝，避免伪造回调把订单改成已支付
        return false;
    }

    @Override
    public RefundResult refund(PayBill bill, String refundNumber, BigDecimal amount) {
        return new RefundResult(false, "支付宝渠道尚未接入，无法退款");
    }

    @Override
    public RefundQueryStatus queryRefund(PayBill bill, String refundNumber) {
        throw new BusinessException(ResultCode.PAY_FAILED, "支付宝渠道尚未接入，无法查询退款");
    }
}
