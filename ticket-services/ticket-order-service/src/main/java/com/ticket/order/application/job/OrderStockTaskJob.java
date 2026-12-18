package com.ticket.order.application.job;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.order.application.OrderAdmissionService;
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
    private final OrderAdmissionService admissionService;
    private final TaskTracing tracing;

    public OrderStockTaskJob(OrderStockTaskMapper tasks, ProgramClient programClient,
                             OrderAdmissionService admissionService, TaskTracing tracing) {
        this.tasks = tasks;
        this.programClient = programClient;
        this.admissionService = admissionService;
        this.tracing = tracing;
    }

    @Scheduled(fixedDelayString = "${ticket.order.stock-task-interval-ms:1000}")
    public void dispatch() {
        for (OrderStockTask task : tasks.findDue(LocalDateTime.now(), 100)) {
            String orderNumber = task.getOrderNumber();
            String operation = task.getOperation();
            try {
                LocalDateTime now = LocalDateTime.now();
                if (tasks.claim(orderNumber, operation, now, now.plusSeconds(15)) == 0) {
                    continue;
                }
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
        } else if (OrderStockTask.RELEASE.equals(task.getOperation())) {
            RemoteResults.requireSuccess(programClient.releaseStock(new StockReleaseRequest(
                    task.getProgramId(), task.getCategoryId(), task.getQuantity(), orderNumber)));
            // 订单取消/超时/退款释放库存时同步释放实名限购额度；失败由票务侧过期回收兜底
            admissionService.release(orderNumber);
        } else {
            throw new IllegalStateException("未知库存任务类型 " + task.getOperation());
        }
        tasks.delete(orderNumber, task.getOperation());
    }
}
