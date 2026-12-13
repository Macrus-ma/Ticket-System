package com.ticket.program.application.job;

import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.StockCacheRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.common.redis.lock.RedisLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 库存对账任务：每天 03:00 比对 Redis 余票与 d_ticket_category.remain_stock。
 * 只告警不自动覆盖，避免把“Redis 正确、DB 落后”的正常中间态反向改坏；
 * 人工确认差异后按 d_stock_log 修数。
 */
@Component
public class StockReconcileJob {

    private final RedisLock redisLock;

    private static final Logger log = LoggerFactory.getLogger(StockReconcileJob.class);

    /** 分批扫描，避免一次性把票档表读进内存 */
    private static final int BATCH_SIZE = 500;

    private final TicketCategoryRepository ticketCategoryRepository;
    private final StockCacheRepository stockCacheRepository;

    public StockReconcileJob(TicketCategoryRepository ticketCategoryRepository,
                             StockCacheRepository stockCacheRepository, RedisLock redisLock) {
        this.redisLock = redisLock;
        this.ticketCategoryRepository = ticketCategoryRepository;
        this.stockCacheRepository = stockCacheRepository;
    }

    @Scheduled(cron = "0 0 3 * * ?")
    public void reconcile() {
        redisLock.runScheduled("ticket:jobs:stock-reconcile", Duration.ofMinutes(2),
                Duration.ofMinutes(5), this::execute);
    }

    private void execute() {
        int offset = 0;
        int checked = 0;
        int mismatched = 0;
        try {
            while (true) {
                List<TicketCategory> batch = ticketCategoryRepository.findAll(offset, BATCH_SIZE);
                if (batch.isEmpty()) {
                    break;
                }
                Map<Long, List<TicketCategory>> categoriesByProgram = batch.stream()
                        .collect(Collectors.groupingBy(TicketCategory::programId));
                for (Map.Entry<Long, List<TicketCategory>> entry : categoriesByProgram.entrySet()) {
                    Map<Long, Integer> redisRemain = stockCacheRepository.getRemainMap(entry.getKey());
                    if (redisRemain.isEmpty()) {
                        // 余票 hash 未初始化或已过期，不能当作差异，否则每天都会误报
                        continue;
                    }
                    for (TicketCategory category : entry.getValue()) {
                        Integer redisValue = redisRemain.get(category.id());
                        if (redisValue == null) {
                            continue;
                        }
                        checked++;
                        if (!redisValue.equals(category.remainStock())) {
                            mismatched++;
                            log.error("库存对账差异 programId={} categoryId={} redisRemain={} dbRemain={}",
                                    entry.getKey(), category.id(), redisValue, category.remainStock());
                        }
                    }
                }
                if (batch.size() < BATCH_SIZE) {
                    break;
                }
                offset += BATCH_SIZE;
            }
            log.info("库存对账任务完成 checkedCategories={} mismatchedCategories={}", checked, mismatched);
        } catch (RuntimeException e) {
            // 定时任务异常不能让调度线程静默退出，记录后下一轮继续
            log.error("库存对账任务执行失败", e);
        }
    }
}
