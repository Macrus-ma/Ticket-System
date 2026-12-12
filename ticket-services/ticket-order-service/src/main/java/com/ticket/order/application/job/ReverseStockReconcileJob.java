package com.ticket.order.application.job;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.order.domain.model.OrderRequest;
import com.ticket.order.domain.model.ReconcileRecord;
import com.ticket.order.domain.reconcile.ReconcileFindingType;
import com.ticket.order.domain.reconcile.ReconcileSeverity;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.domain.repository.ReconcileRecordRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderRequestMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Component
public class ReverseStockReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(ReverseStockReconcileJob.class);
    private static final LocalDateTime FIRST = LocalDateTime.of(2000, 1, 1, 0, 0);
    private final ProgramClient program;
    private final OrderRepository orders;
    private final OrderRequestMapper requests;
    private final ReconcileRecordRepository findings;
    private final MeterRegistry metrics;
    private LocalDateTime afterTime = FIRST;
    private long afterId;

    public ReverseStockReconcileJob(ProgramClient program, OrderRepository orders, OrderRequestMapper requests,
                                    ReconcileRecordRepository findings, MeterRegistry metrics) {
        this.program = program;
        this.orders = orders;
        this.requests = requests;
        this.findings = findings;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${ticket.reconcile.reverse-interval-ms:60000}")
    public void scan() {
        LocalDateTime now = LocalDateTime.now();
        List<StockLogDTO> batch;
        try {
            batch = RemoteResults.requireSuccess(program.listUnreleased(now.minusMinutes(5).toString(), afterTime.toString(), afterId));
        } catch (RuntimeException e) {
            metrics.counter("ticket.order.reconcile.findings", "type", "UNKNOWN", "severity", "WARN").increment();
            log.warn("反向库存对账 UNKNOWN，库存服务不可用", e);
            return;
        }
        for (StockLogDTO stock : batch) {
            try {
                inspect(stock, now);
            } catch (RuntimeException e) {
                record(stock.orderNumber(), ReconcileFindingType.UNKNOWN, now, "反查订单或确认库存释放时失败");
            }
            afterTime = stock.createTime();
            afterId = stock.id();
        }
        if (batch.size() < 100) {
            afterTime = FIRST;
            afterId = 0;
        }
    }

    private void inspect(StockLogDTO stock, LocalDateTime now) {
        String number = stock.orderNumber();
        if (orders.findByOrderNumber(number).isPresent()) {
            return;
        }
        Optional<OrderRequest> request = requests.findByNumber(number);
        if (request.isEmpty() || OrderRequest.CREATED.equals(request.get().getState())) {
            record(number, ReconcileFindingType.ORPHAN_DEDUCT, now, "库存已扣减，未找到可确认的订单或补偿请求");
            return;
        }
        if (OrderRequest.FAILED.equals(request.get().getState())) {
            RemoteResults.requireSuccess(program.releaseStock(new StockReleaseRequest(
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
        findings.save(finding);
        metrics.counter("ticket.order.reconcile.findings",
                "type", type.name(), "severity", finding.getSeverity().name()).increment();
    }
}
