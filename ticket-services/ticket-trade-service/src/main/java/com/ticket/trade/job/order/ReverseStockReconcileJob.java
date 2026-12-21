package com.ticket.trade.job.order;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.redis.lock.RedisLock;
import com.ticket.trade.entity.order.OrderRequest;
import com.ticket.trade.entity.order.ReconcileRecord;
import com.ticket.trade.enums.order.ReconcileFindingType;
import com.ticket.trade.enums.order.ReconcileSeverity;
import com.ticket.trade.mapper.order.OrderRequestMapper;
import com.ticket.trade.repository.order.OrderRepository;
import com.ticket.trade.repository.order.ReconcileRecordRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Component
public class ReverseStockReconcileJob {

    private static final String CURSOR_KEY = "ticket:jobs:reverse-stock-cursor";

    private final RedisLock redisLock;
    private final StringRedisTemplate redis;
    private final long intervalMs;

    private static final Logger log = LoggerFactory.getLogger(ReverseStockReconcileJob.class);
    private static final LocalDateTime FIRST = LocalDateTime.of(2000, 1, 1, 0, 0);
    private final ProgramClient programClient;
    private final OrderRepository orderRepository;
    private final OrderRequestMapper orderRequestMapper;
    private final ReconcileRecordRepository reconcileRecordRepository;
    private final MeterRegistry meterRegistry;

    public ReverseStockReconcileJob(ProgramClient programClient, OrderRepository orderRepository, OrderRequestMapper orderRequestMapper,
                                    ReconcileRecordRepository reconcileRecordRepository, MeterRegistry meterRegistry, RedisLock redisLock,
                                    StringRedisTemplate redis,
                                    @Value("${ticket.reconcile.reverse-interval-ms:60000}")
                                    long intervalMs) {
        this.redisLock = redisLock;
        this.redis = redis;
        this.intervalMs = intervalMs;
        this.programClient = programClient;
        this.orderRepository = orderRepository;
        this.orderRequestMapper = orderRequestMapper;
        this.reconcileRecordRepository = reconcileRecordRepository;
        this.meterRegistry = meterRegistry;
    }

    @Scheduled(fixedDelayString = "${ticket.reconcile.reverse-interval-ms:60000}")
    public void scan() {
        redisLock.runScheduled("ticket:jobs:reverse-stock-reconcile", Duration.ofMinutes(2),
                Duration.ofMillis(intervalMs), this::execute);
    }

    private void execute() {
        LocalDateTime now = LocalDateTime.now();
        String saved = redis.opsForValue().get(CURSOR_KEY);
        Cursor cursor = saved == null ? new Cursor(FIRST.toString(), 0) : readCursor(saved);
        List<StockLogDTO> batch;
        try {
            batch = RemoteResults.requireSuccess(programClient.listUnreleased(now.minusMinutes(5).toString(), cursor.time(), cursor.id()));
        } catch (RuntimeException e) {
            meterRegistry.counter("ticket.order.reconcile.findings", "type", "UNKNOWN", "severity", "WARN").increment();
            log.warn("反向库存对账 UNKNOWN，库存服务不可用", e);
            return;
        }
        for (StockLogDTO stock : batch) {
            try {
                inspect(stock, now);
            } catch (RuntimeException e) {
                record(stock.orderNumber(), ReconcileFindingType.UNKNOWN, now, "反查订单或确认库存释放时失败");
            }
        }
        if (batch.size() < 100) {
            redis.delete(CURSOR_KEY);
        } else {
            StockLogDTO last = batch.getLast();
            redis.opsForValue().set(CURSOR_KEY, last.createTime() + "|" + last.id());
        }
    }

    private Cursor readCursor(String saved) {
        int separator = saved.indexOf('|');
        return new Cursor(saved.substring(0, separator), Long.parseLong(saved.substring(separator + 1)));
    }

    private record Cursor(String time, long id) {
    }

    private void inspect(StockLogDTO stock, LocalDateTime now) {
        String number = stock.orderNumber();
        if (orderRepository.findByOrderNumber(number).isPresent()) {
            return;
        }
        Optional<OrderRequest> request = orderRequestMapper.findByNumber(number);
        if (request.isEmpty() || OrderRequest.CREATED.equals(request.get().getState())) {
            record(number, ReconcileFindingType.ORPHAN_DEDUCT, now, "库存已扣减，未找到可确认的订单或补偿请求");
            return;
        }
        if (OrderRequest.FAILED.equals(request.get().getState())) {
            RemoteResults.requireSuccess(programClient.releaseStock(new StockReleaseRequest(
                    stock.programId(), stock.categoryId(), stock.quantity(), number)));
        }
    }

    private void record(String number, ReconcileFindingType type, LocalDateTime now, String detail) {
        ReconcileRecord finding = new ReconcileRecord();
        finding.setOrderNumber(number);
        finding.setType(type);
        finding.setSeverity(type == ReconcileFindingType.UNKNOWN ? ReconcileSeverity.WARN : ReconcileSeverity.ERROR);
        finding.setCheckedAt(now);
        finding.setDetail(detail);
        reconcileRecordRepository.save(finding);
        meterRegistry.counter("ticket.order.reconcile.findings",
                "type", type.name(), "severity", finding.getSeverity().name()).increment();
    }
}
