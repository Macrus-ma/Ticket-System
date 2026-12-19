package com.ticket.pay.infrastructure.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 支付宝沙箱/生产渠道配置。默认关闭；启用时必须通过环境变量提供应用私钥与支付宝公钥，
 * 密钥不写入受 Git 跟踪的文件。公钥模式 RSA2，电脑网站支付（alipay.trade.page.pay）。
 */
@Data
@ConfigurationProperties(prefix = "ticket.pay.alipay")
public class AlipayProperties {

    private boolean enabled;

    private String appId;

    /** 应用私钥（PKCS8 Base64，可带或不带 PEM 头尾）。 */
    private String privateKey;

    /** 支付宝公钥（X509 Base64，可带或不带 PEM 头尾）。 */
    private String alipayPublicKey;

    /** 沙箱网关默认值；生产切换为 https://openapi.alipay.com/gateway.do。 */
    private String gatewayUrl = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";

    private String notifyUrl;

    private String returnUrl;

    private String productCode = "FAST_INSTANT_TRADE_PAY";

    private String subjectPrefix = "票务订单 ";

    private int connectTimeoutMs = 3000;

    private int readTimeoutMs = 8000;

    /** 渠道日账单压缩包最大允许字节数，防止下载异常或超大文件拖垮对账任务。 */
    private int billMaxBytes = 20 * 1024 * 1024;

    /** 支付查单补偿：扫描间隔、最小账龄、最大账龄、每批数量。 */
    private long queryIntervalMs = 60_000L;

    private long queryInitialDelayMs = 60_000L;

    private long queryMinAgeMinutes = 2L;

    private long queryMaxAgeHours = 24L;

    private int queryBatchSize = 100;

    private long queryBaseBackoffMinutes = 1L;

    private long queryMaxBackoffMinutes = 30L;
}
