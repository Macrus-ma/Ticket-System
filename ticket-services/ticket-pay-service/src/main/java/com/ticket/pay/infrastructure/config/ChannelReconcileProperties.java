package com.ticket.pay.infrastructure.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 渠道侧对账参数：默认 T+1 对前一自然日，手动可指定窗口；主对账只报告不自动修复。
 */
@Data
@ConfigurationProperties(prefix = "ticket.pay.channel-reconcile")
public class ChannelReconcileProperties {

    private boolean enabled = true;

    private String channel = "ALIPAY";

    private String cron = "0 20 2 * * *";

    /** 单次扫描本地支付单/退款单的上限，达到上限时批次标记为 PARTIAL 提示人工缩小窗口。 */
    private int maxScan = 5000;

    /** 手动指定窗口最多跨越的自然日数。 */
    private int maxWindowDays = 7;

    private long lockLeaseMinutes = 30L;

    private long minimumIntervalMinutes = 60L;
}
