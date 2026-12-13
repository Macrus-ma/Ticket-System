package com.ticket.order.application.job;

import com.ticket.order.application.reconcile.ReconcileApplicationService;
import com.ticket.order.application.reconcile.ReconcileCommand;
import com.ticket.order.application.reconcile.ReconcileFindingView;
import com.ticket.order.application.reconcile.ReconcileReport;
import com.ticket.common.redis.lock.RedisLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 定时对账任务：每 30 分钟扫描最近 1 小时订单。
 * <p>
 * 为什么默认 30 分钟 / 1 小时：窗口翻倍覆盖可以让相邻两轮有重叠，避免上一轮因为服务抖动漏扫；
 * 只记录 ERROR 日志 + 落库，不自动修数据——补扣/补释放/补退款一旦误判会造成二次超卖或重复退款，
 * 风险高于晚一点人工处理，先暴露问题更稳。
 * </p>
 * <p>
 * 所有参数都有 @Value 默认值，不需要改 application.yml 就能跑；需要调整时用环境变量或启动参数覆盖。
 * </p>
 */
@Component
public class ReconcileJob {

    private final RedisLock redisLock;
    private final long intervalMs;

    private static final Logger log = LoggerFactory.getLogger(ReconcileJob.class);

    /** 单条日志里最多打印的发现项数量，避免一轮几千条 finding 打爆日志 */
    private static final int MAX_LOGGED_FINDINGS = 20;

    private final ReconcileApplicationService reconcileApplicationService;
    private final long windowMinutes;
    private final int maxScan;
    private final int pageSize;

    public ReconcileJob(ReconcileApplicationService reconcileApplicationService,
                        @Value("${ticket.reconcile.window-minutes:60}") long windowMinutes,
                        @Value("${ticket.reconcile.max-scan:500}") int maxScan,
                        @Value("${ticket.reconcile.page-size:100}") int pageSize, RedisLock redisLock,
                        @Value("${ticket.reconcile.interval-ms:1800000}") long intervalMs) {
        this.redisLock = redisLock;
        this.intervalMs = intervalMs;
        this.reconcileApplicationService = reconcileApplicationService;
        this.windowMinutes = windowMinutes;
        this.maxScan = maxScan;
        this.pageSize = pageSize;
    }

    /**
     * fixedDelay 而不是 fixedRate：上一轮跑得慢时下一轮顺延，避免任务堆积把线程池占满。
     */
    @Scheduled(fixedDelayString = "${ticket.reconcile.interval-ms:1800000}")
    public void run() {
        redisLock.runScheduled("ticket:jobs:order-reconcile", Duration.ofMinutes(2),
                Duration.ofMillis(intervalMs), this::execute);
    }

    private void execute() {
        LocalDateTime to = LocalDateTime.now();
        LocalDateTime from = to.minusMinutes(windowMinutes);
        try {
            ReconcileReport report = reconcileApplicationService.reconcile(
                    new ReconcileCommand(from, to, maxScan, pageSize, true));
            if (report.findingCount() == 0) {
                log.info("定时对账完成，未发现异常 from={} to={} scanned={}", from, to, report.scanned());
                return;
            }
            // 有发现项就用 ERROR 级别输出：日志告警规则按 ERROR 抓取，保证问题不会被 INFO 淹没
            log.error("定时对账发现异常 from={} to={} scanned={} findings={} countsByType={} countsBySeverity={}",
                    from, to, report.scanned(), report.findingCount(),
                    report.countByType(), report.countBySeverity());
            int logged = 0;
            for (ReconcileFindingView finding : report.findings()) {
                if (logged++ >= MAX_LOGGED_FINDINGS) {
                    log.error("定时对账发现项过多，仅打印前 {} 条，完整结果见 d_reconcile_record", MAX_LOGGED_FINDINGS);
                    break;
                }
                log.error("对账发现项 orderNumber={} type={} severity={} detail={}",
                        finding.orderNumber(), finding.type(), finding.severity(), finding.detail());
            }
        } catch (RuntimeException e) {
            // 调度线程抛异常会让后续任务不再触发，这里必须兜住，让下一轮继续扫描
            log.error("定时对账任务异常，等待下一轮重试 from={} to={}", from, to, e);
        }
    }
}
