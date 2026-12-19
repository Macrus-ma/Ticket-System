package com.ticket.ticket.infrastructure.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 票务模块配置：密钥、限购默认值与核销时间窗。
 * 密钥只从环境变量注入，配置中心只放可调阈值。
 */
@Data
@ConfigurationProperties(prefix = "ticket.ticket")
public class TicketProperties {

    /** 证件号 HMAC-SHA256 密钥，至少 32 位 */
    private String idHmacKey = "";

    /** 票码二维码 HMAC 签名密钥，至少 32 位 */
    private String qrSigningKey = "";

    private Quota quota = new Quota();

    private Verify verify = new Verify();

    private Issue issue = new Issue();

    private Change change = new Change();

    @Data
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

    @Data
    public static class Verify {

        /** 默认开演前多少分钟开始可核销 */
        private int earlyMinutes = 120;

        /** 默认开演后多少分钟内仍可核销 */
        private int lateMinutes = 30;

        /** 管理员撤销核销的时限：必须在开演前且距原核销不超过该分钟数 */
        private int revokeWindowMinutes = 30;
    }

    @Data
    public static class Issue {

        /** 支付成功超过多少分钟仍未出票时，自动发起整单退款 */
        private int autoRefundDelayMinutes = 15;

        /** 已支付订单补票/出票超时巡检间隔（毫秒） */
        private long reconcileIntervalMs = 60_000L;

        /** 巡检默认回看的小时数；管理端手动补票可指定更早时间 */
        private int reconcileLookbackHours = 24;

        /** 巡检每批拉取的已支付订单数 */
        private int reconcileBatchSize = 100;

        /** 退款任务重试扫描间隔（毫秒） */
        private long refundRetryIntervalMs = 10_000L;

        /** 出票失败自动退款的最大失败重试次数 */
        private int refundMaxRetries = 5;
    }

    @Data
    public static class Change {

        /** 改签补款等待支付超时时间（秒），默认 10 分钟 */
        private long payTimeoutSeconds = 600;
    }
}
