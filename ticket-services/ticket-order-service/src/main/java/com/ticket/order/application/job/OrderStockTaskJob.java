package com.ticket.order.application.job;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.order.application.support.RemoteResults;
import com.ticket.order.domain.model.OrderStockTask;
import com.ticket.order.infrastructure.persistence.mapper.OrderStockTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Component
public class OrderStockTaskJob {

    private static final Logger log = LoggerFactory.getLogger(OrderStockTaskJob.class);
    private final OrderStockTaskMapper tasks;
    private final ProgramClient programClient;
    private final TaskTracing tracing;

    public OrderStockTaskJob(OrderStockTaskMapper tasks, ProgramClient programClient, TaskTracing tracing) {
        this.tasks = tasks;
        this.programClient = programClient;
        this.tracing = tracing;
    }

    @Scheduled(fixedDelayString = "${ticket.order.stock-task-interval-ms:1000}")
    public void dispatch() {
        LocalDateTime now = LocalDateTime.now();
        for (OrderStockTask task : tasks.findDue(now, 100)) {
            String orderNumber = task.getOrderNumber();
            String operation = task.getOperation();
            if (tasks.claim(orderNumber, operation, now, now.plusSeconds(15)) == 0) {
                continue;
            }
            try {
                tracing.run(task.getTraceparent(), "order.stock-task", () -> deliver(task));
            } catch (RuntimeException e) {
                log.warn("库存任务等待重试 orderNumber={} operation={}", orderNumber, operation, e);
            }
        }
    }

    private void deliver(OrderStockTask task) {
        String orderNumber = task.getOrderNumber();
        if (OrderStockTask.CONFIRM.equals(task.getOperation())) {
            RemoteResults.requireSuccess(programClient.confirmSeats(new SeatConfirmRequest(orderNumber)));
        } else {
            RemoteResults.requireSuccess(programClient.releaseStock(new StockReleaseRequest(
                    task.getProgramId(), task.getCategoryId(), task.getQuantity(), orderNumber)));
        }
        tasks.delete(orderNumber, task.getOperation());
    }
}
