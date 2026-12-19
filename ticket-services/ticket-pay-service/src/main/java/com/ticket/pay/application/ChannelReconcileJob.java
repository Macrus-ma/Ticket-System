package com.ticket.pay.application;

import com.ticket.common.redis.lock.RedisLock;
import com.ticket.pay.domain.reconcile.ChannelReconcileCommand;
import com.ticket.pay.domain.reconcile.ChannelReconcileReport;
import com.ticket.pay.domain.reconcile.ChannelReconcileService;
import com.ticket.pay.infrastructure.config.AlipayProperties;
import com.ticket.pay.infrastructure.config.ChannelReconcileProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 渠道对账定时任务：默认每天凌晨对前一自然日执行一次，使用 Redis 锁避免多实例重复跑；
 * 主对账只报告差异，不自动修复。
 */
@Service
@RequiredArgsConstructor
public class ChannelReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(ChannelReconcileJob.class);

    private final ChannelReconcileService reconcileService;

    private final ChannelReconcileProperties properties;

    private final AlipayProperties alipayProperties;

    private final RedisLock redisLock;

    @Scheduled(cron = "${ticket.pay.channel-reconcile.cron:0 20 2 * * *}")
    public void run() {
        if (!properties.isEnabled()) {
            return;
        }
        String channel = properties.getChannel() == null ? "ALIPAY" : properties.getChannel().trim().toUpperCase();
        if ("ALIPAY".equals(channel) && !alipayProperties.isEnabled()) {
            log.debug("支付宝渠道未开启，跳过渠道对账");
            return;
        }
        redisLock.runScheduled("ticket:jobs:pay-channel-reconcile",
                Duration.ofMinutes(Math.max(1L, properties.getLockLeaseMinutes())),
                Duration.ofMinutes(Math.max(1L, properties.getMinimumIntervalMinutes())),
                () -> execute(channel));
    }

    private void execute(String channel) {
        LocalDate yesterday = LocalDate.now().minusDays(1);
        LocalDateTime from = yesterday.atStartOfDay();
        LocalDateTime to = from.plusDays(1);
        try {
            ChannelReconcileReport report = reconcileService.reconcile(
                    new ChannelReconcileCommand(channel, from, to, "SCHEDULE", null));
            log.info("渠道对账完成 batchNo={} channel={} status={} findings={}",
                    report.batch().getBatchNo(), channel, report.batch().getStatus(),
                    report.batch().getFindingCount());
        } catch (RuntimeException e) {
            log.error("渠道对账任务失败 channel={} from={} to={}", channel, from, to, e);
        }
    }
}
