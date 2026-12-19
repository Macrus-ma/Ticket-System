package com.ticket.pay.infrastructure.channel.alipay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.ticket.pay.domain.channel.PayCallbackRequest;
import com.ticket.pay.domain.channel.PayCreateResult;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.PaymentQueryResult;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.channel.AlipayPaymentChannel;
import com.ticket.pay.infrastructure.config.AlipayProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 离线验证支付宝协议：自签 RSA 密钥对 + 本地 HTTP 桩模拟网关/验签，不访问真实支付宝、不需要沙箱凭据。
 */
class AlipayProtocolTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final String APP_ID = "2026121900000001";

    private static KeyPair keyPair;

    private static HttpServer server;

    private static AlipayProperties properties;

    private static AlipayClient client;

    private static final Map<String, String> responses = new ConcurrentHashMap<>();

    @BeforeAll
    static void startGatewayStub() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gateway.do", AlipayProtocolTest::handleGateway);
        server.start();
        properties = new AlipayProperties();
        properties.setEnabled(true);
        properties.setAppId(APP_ID);
        properties.setPrivateKey(Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded()));
        properties.setAlipayPublicKey(Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded()));
        properties.setGatewayUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/gateway.do");
        properties.setNotifyUrl("https://ticket.example.test/api/pay/callback/alipay");
        properties.setReturnUrl("https://ticket.example.test/orders?paymentReturn=1");
        client = new AlipayClient(properties, OBJECT_MAPPER);
    }

    @AfterAll
    static void stopGatewayStub() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("page.pay 跳转地址带完整签名参数与业务字段")
    void buildsSignedPagePayUrl() {
        PayBill bill = bill("P1234567890", new BigDecimal("100.00"));
        String url = client.pagePayUrl(bill);
        URI uri = URI.create(url);
        Map<String, String> params = parseForm(uri.getRawQuery());

        assertThat(uri.getPath()).isEqualTo("/gateway.do");
        assertThat(params).containsEntry("app_id", APP_ID)
                .containsEntry("method", "alipay.trade.page.pay")
                .containsEntry("sign_type", "RSA2")
                .containsEntry("notify_url", properties.getNotifyUrl())
                .containsEntry("return_url", properties.getReturnUrl());
        assertThat(AlipaySignature.verify(params, keyPair.getPublic())).isTrue();
        JsonNode biz = readJson(params.get("biz_content"));
        assertThat(biz.path("out_trade_no").asText()).isEqualTo("P1234567890");
        assertThat(biz.path("product_code").asText()).isEqualTo("FAST_INSTANT_TRADE_PAY");
        assertThat(biz.path("total_amount").asText()).isEqualTo("100.00");
        assertThat(biz.path("subject").asText()).contains("1234567890");
    }

    @Test
    @DisplayName("渠道创建返回支付地址，查单/退款/退款查询按支付宝响应字段正确映射")
    void mapsQueryRefundAndRefundQueryResponses() {
        PayBill bill = bill("P1234567890", new BigDecimal("100.00"));
        PaymentChannel channel = new AlipayPaymentChannel(properties, client, repositoryFor(bill));

        PayCreateResult created = channel.create(bill);
        assertThat(created.channel()).isEqualTo("ALIPAY");
        assertThat(created.payUrl()).startsWith("http://127.0.0.1:");

        responses.put("alipay.trade.query", """
                {"code":"10000","msg":"Success","out_trade_no":"P1234567890",
                 "trade_no":"2026121922000001","trade_status":"TRADE_SUCCESS",
                 "total_amount":"100.00","send_pay_date":"2026-12-19 22:00:00"}""");
        PaymentQueryResult query = channel.query(bill);
        assertThat(query.status()).isEqualTo(PaymentQueryResult.Status.PAID);
        assertThat(query.tradeNumber()).isEqualTo("2026121922000001");
        assertThat(query.amount()).isEqualByComparingTo("100.00");
        assertThat(query.paidTime()).isEqualTo(LocalDateTime.of(2026, 12, 19, 22, 0, 0));

        responses.put("alipay.trade.query", """
                {"code":"40004","msg":"Business Failed","sub_code":"ACQ.TRADE_NOT_EXIST"}""");
        assertThat(channel.query(bill).status()).isEqualTo(PaymentQueryResult.Status.NOT_FOUND);

        responses.put("alipay.trade.query", """
                {"code":"10000","msg":"Success","trade_status":"TRADE_CLOSED","total_amount":"100.00"}""");
        assertThat(channel.query(bill).status()).isEqualTo(PaymentQueryResult.Status.CLOSED);

        responses.put("alipay.trade.refund", """
                {"code":"10000","msg":"Success","fund_change":"Y","out_request_no":"R-1"}""");
        RefundResult refund = channel.refund(bill, "R-1", new BigDecimal("40.00"));
        assertThat(refund.success()).isTrue();

        responses.put("alipay.trade.fastpay.refund.query", """
                {"code":"10000","msg":"Success","refund_status":"REFUND_SUCCESS","out_request_no":"R-1"}""");
        assertThat(channel.queryRefund(bill, "R-1")).isEqualTo(PaymentChannel.RefundQueryStatus.SUCCEEDED);
        responses.put("alipay.trade.fastpay.refund.query", """
                {"code":"10000","msg":"Success","out_request_no":"R-1"}""");
        assertThat(channel.queryRefund(bill, "R-1")).isEqualTo(PaymentChannel.RefundQueryStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("日账单下载地址走签名网关校验，业务失败时包含支付宝错误描述")
    void queriesBillDownloadUrl() {
        responses.put("alipay.data.dataservice.bill.downloadurl.query", """
                {"code":"10000","msg":"Success","bill_download_url":"https://example.test/bill.zip"}""");
        assertThat(client.queryBillDownloadUrl("2026-12-19")).isEqualTo("https://example.test/bill.zip");

        responses.put("alipay.data.dataservice.bill.downloadurl.query", """
                {"code":"40004","msg":"Business Failed","sub_code":"BILL_NOT_EXIST","sub_msg":"账单不存在"}""");
        assertThatThrownBy(() -> client.queryBillDownloadUrl("2026-12-19"))
                .isInstanceOf(AlipayException.class)
                .hasMessageContaining("BILL_NOT_EXIST");
    }

    @Test
    @DisplayName("回调验签通过后核对 appId/商户单号/金额，篡改或错误密钥一律拒绝")
    void verifiesCallbackSignatureAndAmount() {
        PayBill bill = bill("P1234567890", new BigDecimal("100.00"));
        PaymentChannel channel = new AlipayPaymentChannel(properties, client, repositoryFor(bill));
        Map<String, String> params = callbackParams("100.00", "TRADE_SUCCESS");
        params.put("sign", AlipaySignature.sign(params, keyPair.getPrivate()));

        PayCallbackRequest request = new PayCallbackRequest("P1234567890", "2026121922000001",
                new BigDecimal("100.00"), "ALIPAY", params);
        assertThat(channel.verifyCallback(request)).isTrue();

        Map<String, String> tampered = new LinkedHashMap<>(params);
        tampered.put("total_amount", "99.00");
        assertThat(channel.verifyCallback(new PayCallbackRequest("P1234567890", "2026121922000001",
                new BigDecimal("99.00"), "ALIPAY", tampered))).isFalse();

        Map<String, String> wrongApp = callbackParams("100.00", "TRADE_SUCCESS");
        wrongApp.put("app_id", "other-app");
        wrongApp.put("sign", AlipaySignature.sign(wrongApp, keyPair.getPrivate()));
        assertThat(channel.verifyCallback(new PayCallbackRequest("P1234567890", "2026121922000001",
                new BigDecimal("100.00"), "ALIPAY", wrongApp))).isFalse();

        assertThat(channel.verifyCallback(new PayCallbackRequest("P1234567890", "2026121922000001",
                new BigDecimal("100.00"), "ALIPAY", Map.of()))).isFalse();
    }

    @Test
    @DisplayName("响应签名不匹配或配置缺失时拒绝信任响应")
    void rejectsUnsignedOrMisconfiguredResponses() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair other = generator.generateKeyPair();
        AlipayProperties wrongKey = new AlipayProperties();
        wrongKey.setEnabled(true);
        wrongKey.setAppId(APP_ID);
        wrongKey.setPrivateKey(Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded()));
        wrongKey.setAlipayPublicKey(Base64.getEncoder().encodeToString(other.getPublic().getEncoded()));
        wrongKey.setGatewayUrl(properties.getGatewayUrl());
        wrongKey.setNotifyUrl(properties.getNotifyUrl());
        wrongKey.setReturnUrl(properties.getReturnUrl());
        AlipayClient mismatched = new AlipayClient(wrongKey, OBJECT_MAPPER);
        responses.put("alipay.trade.query", """
                {"code":"10000","msg":"Success","trade_status":"TRADE_SUCCESS"}""");

        assertThatThrownBy(() -> mismatched.execute("alipay.trade.query", Map.of("out_trade_no", "P1")))
                .isInstanceOf(AlipayException.class)
                .hasMessageContaining("验签");

        AlipayProperties missingKey = new AlipayProperties();
        missingKey.setEnabled(true);
        missingKey.setAppId(APP_ID);
        missingKey.setGatewayUrl(properties.getGatewayUrl());
        missingKey.setNotifyUrl(properties.getNotifyUrl());
        missingKey.setReturnUrl(properties.getReturnUrl());
        assertThatThrownBy(() -> new AlipayClient(missingKey, OBJECT_MAPPER))
                .isInstanceOf(AlipayException.class)
                .hasMessageContaining("private-key");
    }

    private static void handleGateway(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> params = parseForm(body);
        String method = params.getOrDefault("method", "");
        boolean requestSignatureValid = AlipaySignature.verify(params, keyPair.getPublic());
        if (!requestSignatureValid) {
            byte[] error = "{\"error\":\"invalid request signature\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(400, error.length);
            exchange.getResponseBody().write(error);
            exchange.close();
            return;
        }
        String responseObject = responses.getOrDefault(method,
                "{\"code\":\"20000\",\"msg\":\"Service Unavailable\"}");
        String sign = signRaw(responseObject);
        String responseJson = "{\"" + method + "_response\":" + responseObject + ",\"sign\":\"" + sign + "\"}";
        byte[] bytes = responseJson.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String signRaw(String content) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(keyPair.getPrivate());
            signature.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, String> callbackParams(String amount, String status) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("app_id", APP_ID);
        params.put("out_trade_no", "P1234567890");
        params.put("trade_no", "2026121922000001");
        params.put("total_amount", amount);
        params.put("trade_status", status);
        params.put("sign_type", "RSA2");
        params.put("charset", "utf-8");
        return params;
    }

    private static Map<String, String> parseForm(String form) {
        Map<String, String> result = new LinkedHashMap<>();
        if (form == null || form.isBlank()) {
            return result;
        }
        for (String pair : form.split("&")) {
            int index = pair.indexOf('=');
            if (index <= 0) {
                continue;
            }
            result.put(URLDecoder.decode(pair.substring(0, index), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8));
        }
        return result;
    }

    private static JsonNode readJson(String text) {
        try {
            return OBJECT_MAPPER.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static PayBill bill(String outOrderNo, BigDecimal amount) {
        PayBill bill = new PayBill();
        bill.setOutOrderNo(outOrderNo);
        bill.setOrderNumber("1234567890");
        bill.setUserId(1L);
        bill.setAmount(amount);
        bill.setChannel("ALIPAY");
        return bill;
    }

    private static PayBillRepository repositoryFor(PayBill bill) {
        return (PayBillRepository) Proxy.newProxyInstance(PayBillRepository.class.getClassLoader(),
                new Class<?>[]{PayBillRepository.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "findByOutOrderNo" -> Optional.of(bill);
                    case "findByOrderNumber" -> Optional.of(bill);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
