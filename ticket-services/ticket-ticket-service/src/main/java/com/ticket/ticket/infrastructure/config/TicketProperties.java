package com.ticket.ticket.infrastructure.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 票务服务配置：密钥、出票事件主题、限购默认值与核销时间窗。
 * 密钥只从环境变量注入，配置中心只放可调阈值。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.ticket")
public class TicketProperties {

    /** 证件号 HMAC-SHA256 密钥，至少 32 位 */
    private String idHmacKey = "";

    /** 票码二维码 HMAC 签名密钥，至少 32 位 */
    private String qrSigningKey = "";

    private String orderPaidTopic = "order-paid";

    private Quota quota = new Quota();

    private Verify verify = new Verify();

    @Getter
    @Setter
    public static class Quota {

        /** 每账号每场默认限购票数 */
        private int maxPerAccount = 6;

        /** 每证件每场默认限购票数 */
        private int maxPerId = 1;

        /** 订单过期后额度占用的额外宽限时间（分钟），防止支付与释放竞态 */
        private int reservationGraceMinutes = 5;

        /** 过期额度清理任务间隔（毫秒） */
        private long cleanupIntervalMs = 30_000L;
    }

    @Getter
    @Setter
    public static class Verify {

        /** 默认开演前多少分钟开始可核销 */
        private int earlyMinutes = 120;

        /** 默认开演后多少分钟内仍可核销 */
        private int lateMinutes = 30;
    }
}
