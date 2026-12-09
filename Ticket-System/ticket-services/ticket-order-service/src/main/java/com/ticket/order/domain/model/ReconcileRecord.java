package com.ticket.order.domain.model;

import com.ticket.order.domain.reconcile.ReconcileFindingType;
import com.ticket.order.domain.reconcile.ReconcileSeverity;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 对账结果记录（落库模型）。
 * <p>
 * 一次扫描里同一个订单的同一类问题只写一条，checkedAt 是扫描批次时间，
 * 与 orderNumber + type 组成唯一键，保证重复扫描（同秒内）不会产生重复行，
 * 跨批次则保留历史，便于看问题是“新出现”还是“一直没修”。
 * </p>
 */
@Getter
@Setter
public class ReconcileRecord {

    private Long id;
    private String orderNumber;
    private ReconcileFindingType type;
    private ReconcileSeverity severity;
    private String detail;
    private LocalDateTime checkedAt;
    private LocalDateTime createTime;
}
