package com.ticket.order.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 对账结果 PO。
 * <p>
 * 与 d_order 同分片（按 order_number 基因），因此对账记录和订单行物理同位；
 * 一次对账扫描会跨 8 个分片写，但每条记录都能按订单号点查回来。
 * </p>
 */
@Getter
@Setter
@TableName("d_reconcile_record")
public class ReconcileRecordPO extends BasePO {

    private String orderNumber;
    /** 发现项类型，见 ReconcileFindingType */
    private String type;
    /** 级别，见 ReconcileSeverity */
    private String severity;
    private String detail;
    /** 对账批次时间（同一批扫描共用同一个值） */
    private LocalDateTime checkedAt;
}
