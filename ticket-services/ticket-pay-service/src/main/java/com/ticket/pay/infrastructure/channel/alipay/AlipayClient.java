package com.ticket.pay.infrastructure.channel.alipay;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.infrastructure.config.AlipayProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 支付宝最小协议客户端：拼装公共参数与 biz_content、RSA2 签名、表单 POST 调网关、
 * 校验响应签名后返回业务响应节点。只支持本项目用到的 page.pay / trade.query / trade.refund / refund.query。
 */
public class AlipayClient {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final ZoneId ALIPAY_ZONE = ZoneId.of("Asia/Shanghai");

    private final AlipayProperties properties;

    private final ObjectMapper objectMapper;

    private final PrivateKey privateKey;

    private final PublicKey alipayPublicKey;

    private final RestClient restClient;

    public AlipayClient(AlipayProperties properties, ObjectMapper objectMapper) {
        validate(properties);
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.privateKey = AlipaySignature.loadPrivateKey(properties.getPrivateKey());
        this.alipayPublicKey = AlipaySignature.loadPublicKey(properties.getAlipayPublicKey());
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(Math.max(100, properties.getConnectTimeoutMs())));
        requestFactory.setReadTimeout(Duration.ofMillis(Math.max(100, properties.getReadTimeoutMs())));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    /**
     * 生成电脑网站支付收银台地址：参数按支付宝规则签名后 URL 编码，前端新窗口打开即可。
     */
    public String pagePayUrl(PayBill bill) {
        if (bill.getAmount() == null || bill.getAmount().signum() <= 0) {
            throw new AlipayException("支付金额不合法");
        }
        Map<String, Object> bizContent = new LinkedHashMap<>();
        bizContent.put("out_trade_no", bill.getOutOrderNo());
        bizContent.put("product_code", properties.getProductCode());
        bizContent.put("total_amount", bill.getAmount().setScale(2, RoundingMode.HALF_UP).toPlainString());
        bizContent.put("subject", properties.getSubjectPrefix() + bill.getOrderNumber());
        Map<String, String> params = commonParams("alipay.trade.page.pay", writeJson(bizContent));
        params.put("notify_url", properties.getNotifyUrl());
        params.put("return_url", properties.getReturnUrl());
        params.put("sign", AlipaySignature.sign(params, privateKey));
        return buildUrl(params);
    }

    /**
     * 调用网关 API 并返回已完成响应验签的业务响应节点。业务码（如 40004）由调用方解释；
     * 传输失败、缺签名或验签失败直接抛 {@link AlipayException}，避免信任未签名的数据。
     */
    public JsonNode execute(String method, Map<String, Object> bizContent) {
        Map<String, String> params = commonParams(method, writeJson(bizContent));
        params.put("sign", AlipaySignature.sign(params, privateKey));
        String body;
        try {
            body = restClient.post().
                    uri(properties.getGatewayUrl()).
                    contentType(MediaType.APPLICATION_FORM_URLENCODED).
                    body(formEncode(params)).
                    retrieve().
                    body(String.class);
        } catch (RestClientException e) {
            throw new AlipayException("调用支付宝接口失败：" + e.getMessage(), e);
        }
        if (body == null || body.isBlank()) {
            throw new AlipayException("支付宝接口返回为空");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (JsonProcessingException e) {
            throw new AlipayException("支付宝响应不是合法 JSON", e);
        }
        String responseKey = method + "_response";
        JsonNode response = root.path(responseKey);
        if (response.isMissingNode() || response.isNull()) {
            throw new AlipayException("支付宝响应缺少 " + responseKey);
        }
        String sign = root.path("sign").asText("");
        String raw = AlipaySignature.extractRawObject(body, responseKey);
        if (sign.isBlank() || raw == null || !AlipaySignature.verifyContent(raw, sign, alipayPublicKey)) {
            throw new AlipayException("支付宝响应验签失败");
        }
        return response;
    }

    /** 查询支付宝交易账单下载地址；链接仅 30 秒有效，调用方应立即下载。 */
    public String queryBillDownloadUrl(String billDate) {
        JsonNode response = execute("alipay.data.dataservice.bill.downloadurl.query",
                Map.of("bill_type", "trade", "bill_date", billDate));
        String code = response.path("code").asText("");
        if (!"10000".equals(code)) {
            throw new AlipayException("支付宝账单下载地址查询失败：" + describe(response));
        }
        String url = response.path("bill_download_url").asText("");
        if (url.isBlank()) {
            throw new AlipayException("支付宝账单下载地址为空");
        }
        return url;
    }

    /** 下载账单压缩包并限制最大字节数；不把临时下载链接写入日志。 */
    public byte[] downloadBill(String downloadUrl) {
        if (downloadUrl == null || downloadUrl.isBlank()) {
            throw new AlipayException("支付宝账单下载地址为空");
        }
        URI uri;
        try {
            uri = URI.create(downloadUrl);
        } catch (IllegalArgumentException e) {
            throw new AlipayException("支付宝账单下载地址格式错误", e);
        }
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
            throw new AlipayException("支付宝账单下载地址协议不受支持");
        }
        byte[] content;
        try {
            content = restClient.get().uri(uri).retrieve().body(byte[].class);
        } catch (RestClientException e) {
            throw new AlipayException("下载支付宝账单失败：" + e.getMessage(), e);
        }
        if (content == null || content.length == 0) {
            throw new AlipayException("支付宝账单下载内容为空");
        }
        if (content.length > Math.max(1, properties.getBillMaxBytes())) {
            throw new AlipayException("支付宝账单文件超过大小限制");
        }
        return content;
    }

    /** 验证回调参数签名（剔除 sign、跳过空值后按字典序 RSA2 验签）。 */
    public boolean verifyCallbackParams(Map<String, String> params) {
        return params != null && AlipaySignature.verify(params, alipayPublicKey);
    }

    private Map<String, String> commonParams(String method, String bizContent) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("app_id", properties.getAppId());
        params.put("method", method);
        params.put("format", "JSON");
        params.put("charset", "utf-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", TIMESTAMP.format(ZonedDateTime.now(ALIPAY_ZONE)));
        params.put("version", "1.0");
        params.put("biz_content", bizContent);
        return params;
    }

    private String describe(JsonNode response) {
        StringBuilder detail = new StringBuilder();
        detail.append("code=").append(response.path("code").asText(""))
                .append(" msg=").append(response.path("msg").asText(""));
        if (!response.path("sub_code").asText("").isBlank()) {
            detail.append(" sub_code=").append(response.path("sub_code").asText(""))
                    .append(" sub_msg=").append(response.path("sub_msg").asText(""));
        }
        return detail.toString();
    }

    private String writeJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AlipayException("构造支付宝 biz_content 失败", e);
        }
    }

    private String formEncode(Map<String, String> params) {
        return params.entrySet().stream().
                map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue())).
                collect(java.util.stream.Collectors.joining("&"));
    }

    private String buildUrl(Map<String, String> params) {
        String gateway = properties.getGatewayUrl();
        String separator = gateway.contains("?") ? "&" : "?";
        return gateway + separator + formEncode(params);
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void validate(AlipayProperties properties) {
        require(properties.getAppId(), "ticket.pay.alipay.app-id");
        require(properties.getPrivateKey(), "ticket.pay.alipay.private-key");
        require(properties.getAlipayPublicKey(), "ticket.pay.alipay.alipay-public-key");
        require(properties.getGatewayUrl(), "ticket.pay.alipay.gateway-url");
        require(properties.getNotifyUrl(), "ticket.pay.alipay.notify-url");
        require(properties.getReturnUrl(), "ticket.pay.alipay.return-url");
    }

    private static void require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new AlipayException("支付宝渠道已开启但缺少配置：" + name);
        }
    }
}
