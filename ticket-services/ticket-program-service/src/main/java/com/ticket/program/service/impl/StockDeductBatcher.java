package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.dto.StockDeductOutcome;
import com.ticket.program.service.StockBatchDeductionService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 无座订单库存扣减的微批处理器。
 * <p>
 * 热点票档的所有订单都会竞争同一条 {@code d_ticket_category} 行；给每次请求单独开事务时，
 * 行锁、事务提交和流水写入被放大成串行点。这里在应用层把同一时刻到达的请求收集成小批，
 * 由一个事务一次性锁票档、扣总量、写各订单流水，从而把行锁次数按批量摊薄。
 * </p>
 * <p>
 * 单条业务失败仍返回给对应请求；批量事务异常则整批回滚并让所有等待方失败，由订单侧补偿重试。
 * 只有显式开启 {@code ticket.program.stock.batch-enabled} 才启动后台线程，默认关闭。
 * </p>
 */
@Component
public class StockDeductBatcher {

    private static final Logger log = LoggerFactory.getLogger(StockDeductBatcher.class);

    private final StockDbService stockDbService;
    private final StockBatchDeductionService batchDeductionService;
    private final boolean enabled;
    private final int batchSize;
    private final int workerCount;
    private final long lingerNanos;
    private final long timeoutMs;
    private final BlockingQueue<Pending> queue = new LinkedBlockingQueue<>();
    private volatile boolean running = true;
    private final List<Thread> workers = new ArrayList<>();

    public StockDeductBatcher(StockDbService stockDbService,
                              StockBatchDeductionService batchDeductionService,
                              @Value("${ticket.program.stock.batch-enabled:false}") boolean enabled,
                              @Value("${ticket.program.stock.batch-size:32}") int batchSize,
                              @Value("${ticket.program.stock.batch-workers:1}") int workerCount,
                              @Value("${ticket.program.stock.batch-linger-micros:1000}") long lingerMicros,
                              @Value("${ticket.program.stock.batch-timeout-ms:3000}") long timeoutMs) {
        this.stockDbService = stockDbService;
        this.batchDeductionService = batchDeductionService;
        this.enabled = enabled;
        this.batchSize = Math.max(1, batchSize);
        this.workerCount = Math.max(1, workerCount);
        this.lingerNanos = TimeUnit.MICROSECONDS.toNanos(Math.max(0, lingerMicros));
        this.timeoutMs = Math.max(1, timeoutMs);
    }

    public boolean isEnabled() {
        return enabled;
    }

    @PostConstruct
    void start() {
        if (!enabled) {
            return;
        }
        for (int index = 0; index < workerCount; index++) {
            Thread worker = new Thread(this::runLoop, "stock-deduct-batcher-" + index);
            worker.setDaemon(true);
            workers.add(worker);
            worker.start();
        }
    }

    @PreDestroy
    void stop() {
        running = false;
        for (Thread worker : workers) {
            worker.interrupt();
        }
    }

    /**
     * 提交一条无座库存扣减并等待批处理结果；超时由调用方按下游异常处理，库存事务仍可能已经提交，
     * 订单侧幂等释放/重试会把它收敛。
     */
    public StockDeductResult deduct(StockDeductRequest request) {
        Pending pending = new Pending(request, new CompletableFuture<>());
        queue.add(pending);
        try {
            return pending.future().get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "库存扣减排队超时，请重试");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "库存扣减等待被中断");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof BusinessException business) {
                throw business;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("库存批量扣减失败", cause);
        }
    }

    private void runLoop() {
        while (running) {
            Pending first;
            try {
                first = queue.poll(50, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (first == null) {
                continue;
            }
            List<Pending> collected = new ArrayList<>();
            collected.add(first);
            long deadline = System.nanoTime() + lingerNanos;
            while (collected.size() < batchSize && running) {
                long remaining = deadline - System.nanoTime();
                try {
                    Pending next = remaining > 0
                            ? queue.poll(remaining, TimeUnit.NANOSECONDS)
                            : queue.poll();
                    if (next == null) {
                        break;
                    }
                    collected.add(next);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            process(collected);
        }
    }

    /** 按票档分组后处理；同一批中重复订单号走原单笔路径，避免批量事务误把重复请求当成两笔库存。 */
    private void process(List<Pending> batch) {
        Map<Long, List<Pending>> groups = new LinkedHashMap<>();
        for (Pending pending : batch) {
            groups.computeIfAbsent(pending.request().categoryId(), key -> new ArrayList<>()).add(pending);
        }
        for (List<Pending> group : groups.values()) {
            List<Pending> unique = new ArrayList<>();
            List<Pending> duplicates = new ArrayList<>();
            Set<String> seenOrders = new HashSet<>();
            for (Pending pending : group) {
                if (seenOrders.add(pending.request().orderNumber())) {
                    unique.add(pending);
                } else {
                    duplicates.add(pending);
                }
            }
            if (!unique.isEmpty()) {
                processBatch(unique);
            }
            for (Pending duplicate : duplicates) {
                try {
                    duplicate.future().complete(stockDbService.deduct(duplicate.request(), SeatMode.NONE));
                } catch (RuntimeException e) {
                    duplicate.future().completeExceptionally(e);
                }
            }
        }
    }

    private void processBatch(List<Pending> items) {
        try {
            List<StockDeductOutcome> outcomes = batchDeductionService.deductBatch(
                    items.stream().map(Pending::request).toList(), SeatMode.NONE);
            for (int index = 0; index < items.size(); index++) {
                CompletableFuture<StockDeductResult> future = items.get(index).future();
                StockDeductOutcome outcome = outcomes.get(index);
                if (outcome.success()) {
                    future.complete(outcome.result());
                } else {
                    future.completeExceptionally(new BusinessException(outcome.errorCode(), outcome.errorMessage()));
                }
            }
        } catch (RuntimeException e) {
            items.forEach(item -> item.future().completeExceptionally(e));
            log.warn("库存批量扣减事务失败，整批回滚 batchSize={}", items.size(), e);
        }
    }

    private record Pending(StockDeductRequest request, CompletableFuture<StockDeductResult> future) {
    }
}
