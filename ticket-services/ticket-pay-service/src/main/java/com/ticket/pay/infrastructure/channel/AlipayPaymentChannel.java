package com.ticket.pay.infrastructure.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.ticket.pay.domain.channel.PayCallbackRequest;
import com.ticket.pay.domain.channel.PayCreateResult;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.PaymentQueryResult;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.channel.RefundQueryResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.channel.alipay.AlipayClient;
import com.ticket.pay.infrastructure.channel.alipay.AlipayException;
import com.ticket.pay.infrastructure.config.AlipayProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 支付宝电脑网站支付渠道（公钥模式 RSA2，默认沙箱网关）。
 * <p>
 * 只实现项目需要的四个接口：page.pay / trade.query / trade.refund / refund.query。
 * 回调验签与金额核对都在这里完成；调用方只需信任 verifyCallback 的 true/false。
 * 默认关闭（ticket.pay.alipay.enabled=false），开启时缺少密钥/回调地址会在启动阶段明确失败。
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "ticket.pay.alipay", name = "enabled", havingValue = "true")
public class AlipayPaymentChannel implements PaymentChannel {

    public static final String CHANNEL_CODE = "ALIPAY";

    private static final DateTimeFormatter ALIPAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AlipayProperties properties;

    private final AlipayClient client;

    private final PayBillRepository payments;

    public AlipayPaymentChannel(AlipayProperties properties, AlipayClient client, PayBillRepository payments) {
        this.properties = properties;
        this.client = client;
        this.payments = payments;
    }

    @Override
    public String code() {
        return CHANNEL_CODE;
    }

    @Override
    public PayCreateResult create(PayBill bill) {
        return new PayCreateResult(bill.getOutOrderNo(), client.pagePayUrl(bill), CHANNEL_CODE);
    }

    @Override
    public boolean verifyCallback(PayCallbackRequest request) {
        if (request == null || request.rawParams() == null || request.rawParams().isEmpty()) {
            return false;
        }
        Map<String, String> params = request.rawParams();
        if (!"RSA2".equalsIgnoreCase(params.getOrDefault("sign_type", ""))
                || !client.verifyCallbackParams(params)) {
            return false;
        }
        // 只接受本应用、本支付单、本金额的通知，避免其他应用的签名通知或金额篡改
        if (!Objects.equals(properties.getAppId(), params.get("app_id"))
                || !Objects.equals(request.outOrderNo(), params.get("out_trade_no"))) {
            return false;
        }
        String tradeNumber = params.get("trade_no");
        if (tradeNumber == null || tradeNumber.isBlank() || !Objects.equals(request.tradeNumber(), tradeNumber)
                || params.get("trade_status") == null || params.get("trade_status").isBlank()) {
            return false;
        }
        BigDecimal notifiedAmount;
        try {
            notifiedAmount = new BigDecimal(params.getOrDefault("total_amount", ""));
        } catch (NumberFormatException e) {
            return false;
        }
        if (request.amount() == null || notifiedAmount.compareTo(request.amount()) != 0) {
            return false;
        }
        return payments.findByOutOrderNo(request.outOrderNo()).
                map(PayBill::getAmount).
                filter(Objects::nonNull).
                filter(amount -> amount.compareTo(notifiedAmount) == 0).
                isPresent();
    }

    @Override
    public RefundResult refund(PayBill bill, String refundNumber, BigDecimal amount) {
        Map<String, Object> bizContent = new LinkedHashMap<>();
        bizContent.put("out_trade_no", bill.getOutOrderNo());
        bizContent.put("refund_amount", amount.setScale(2, RoundingMode.HALF_UP).toPlainString());
        bizContent.put("out_request_no", refundNumber);
        JsonNode response = client.execute("alipay.trade.refund", bizContent);
        String code = response.path("code").asText("");
        if ("10000".equals(code)) {
            return new RefundResult(true, "支付宝退款受理成功");
        }
        if (isSystemError(code)) {
            throw new AlipayException("支付宝退款结果未确认：" + describe(response));
        }
        return new RefundResult(false, "支付宝退款失败：" + describe(response));
    }

    @Override
    public RefundQueryStatus queryRefund(PayBill bill, String refundNumber) {
        return queryRefundDetail(bill, refundNumber).status();
    }

    @Override
    public RefundQueryResult queryRefundDetail(PayBill bill, String refundNumber) {
        Map<String, Object> bizContent = new LinkedHashMap<>();
        bizContent.put("out_trade_no", bill.getOutOrderNo());
        bizContent.put("out_request_no", refundNumber);
        JsonNode response = client.execute("alipay.trade.fastpay.refund.query", bizContent);
        String code = response.path("code").asText("");
        if ("10000".equals(code)) {
            RefundQueryStatus status = "REFUND_SUCCESS".equals(response.path("refund_status").asText(""))
                    ? RefundQueryStatus.SUCCEEDED
                    : RefundQueryStatus.NOT_FOUND;
            return new RefundQueryResult(status, parseAmount(response.path("refund_amount").asText("")));
        }
        if (isSystemError(code)) {
            throw new AlipayException("支付宝退款查询失败：" + describe(response));
        }
        // 业务失败（例如交易尚不存在/退款请求未收到）返回 NOT_FOUND，让重试流程发起幂等退款
        return new RefundQueryResult(RefundQueryStatus.NOT_FOUND, null);
    }

    @Override
    public PaymentQueryResult query(PayBill bill) {
        JsonNode response = client.execute("alipay.trade.query", Map.of("out_trade_no", bill.getOutOrderNo()));
        String code = response.path("code").asText("");
        if ("40004".equals(code)) {
            return "ACQ.TRADE_NOT_EXIST".equals(response.path("sub_code").asText(""))
                    ? PaymentQueryResult.notFound()
                    : new PaymentQueryResult(PaymentQueryResult.Status.UNKNOWN, null, null, null);
        }
        if (!"10000".equals(code)) {
            if (isSystemError(code)) {
                throw new AlipayException("支付宝交易查询失败：" + describe(response));
            }
            return new PaymentQueryResult(PaymentQueryResult.Status.UNKNOWN, null, null, null);
        }
        String tradeStatus = response.path("trade_status").asText("");
        PaymentQueryResult.Status status = switch (tradeStatus) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> PaymentQueryResult.Status.PAID;
            case "WAIT_BUYER_PAY" -> PaymentQueryResult.Status.PENDING;
            case "TRADE_CLOSED" -> PaymentQueryResult.Status.CLOSED;
            default -> PaymentQueryResult.Status.UNKNOWN;
        };
        String paidTimeText = firstNonBlank(response.path("gmt_payment").asText(""),
                response.path("send_pay_date").asText(""));
        LocalDateTime paidTime = parseTime(paidTimeText);
        return new PaymentQueryResult(status, blankToNull(response.path("trade_no").asText("")),
                parseAmount(response.path("total_amount").asText("")), paidTime);
    }

    private boolean isSystemError(String code) {
        return code.isBlank() || "20000".equals(code) || "20001".equals(code);
    }

    private String describe(JsonNode response) {
        String message = response.path("msg").asText("");
        String subMessage = response.path("sub_msg").asText("");
        String subCode = response.path("sub_code").asText("");
        StringBuilder builder = new StringBuilder();
        if (!message.isBlank()) {
            builder.append(message);
        }
        if (!subCode.isBlank()) {
            builder.append(builder.isEmpty() ? "" : "(").append(subCode);
            if (!subMessage.isBlank()) {
                builder.append(":").append(subMessage);
            }
            builder.append(")");
        }
        return builder.isEmpty() ? "未知错误" : builder.toString();
    }

    private BigDecimal parseAmount(String text) {
        try {
            return text == null || text.isBlank() ? null : new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private LocalDateTime parseTime(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.trim(), ALIPAY_TIME);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }

    private String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
