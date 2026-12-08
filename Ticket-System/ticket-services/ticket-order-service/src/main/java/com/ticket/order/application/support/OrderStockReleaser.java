package com.ticket.order.application.support;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.common.core.api.Result;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 库存释放补偿。
 * 释放接口按 orderNumber 幂等（节目服务用 d_stock_log 判重），
 * 所以取消、超时关单、退款、下单失败补偿可以共用同一段逻辑。
 * 释放失败只记录 error 日志：此时订单状态已经变更，抛异常会让调用方误以为可以重试，
 * 由节目服务的对账任务兜底更符合“最终一致”的设计。
 */
@Component
public class OrderStockReleaser {

    private static final Logger log = LoggerFactory.getLogger(OrderStockReleaser.class);

    private final ProgramClient programClient;

    public OrderStockReleaser(ProgramClient programClient) {
        this.programClient = programClient;
    }

    public void release(Order order, String scene) {
        if (order.getItems() == null || order.getItems().isEmpty()) {
            log.warn("订单无票档明细，跳过库存释放 orderNumber={}", order.getOrderNumber());
            return;
        }
        OrderItem item = order.getItems().get(0);
        release(order.getProgramId(), item.getCategoryId(), item.getQuantity(), order.getOrderNumber(), scene);
    }

    public void release(Long programId, Long categoryId, Integer quantity, String orderNumber, String scene) {
        try {
            Result<Void> result = programClient.releaseStock(
                    new StockReleaseRequest(programId, categoryId, quantity, orderNumber));
            if (result == null || !result.isSuccess()) {
                log.error("释放库存失败，等待节目服务对账兜底 scene={} orderNumber={} code={} message={}",
                        scene, orderNumber,
                        result == null ? null : result.code(),
                        result == null ? "依赖服务无响应" : result.message());
            }
        } catch (RuntimeException e) {
            log.error("释放库存失败，等待节目服务对账兜底 scene={} orderNumber={} categoryId={} quantity={}",
                    scene, orderNumber, categoryId, quantity, e);
        }
    }
}
