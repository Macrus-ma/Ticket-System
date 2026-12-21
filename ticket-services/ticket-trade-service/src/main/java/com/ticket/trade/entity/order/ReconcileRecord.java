package com.ticket.trade.entity.order;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import com.ticket.trade.enums.order.ReconcileFindingType;
import com.ticket.trade.enums.order.ReconcileSeverity;
import com.ticket.trade.typehandler.order.ReconcileFindingTypeTypeHandler;
import com.ticket.trade.typehandler.order.ReconcileSeverityTypeHandler;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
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
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_reconcile_record")
public class ReconcileRecord extends BasePO {

    private String orderNumber;
    @TableField(typeHandler = ReconcileFindingTypeTypeHandler.class)
    private ReconcileFindingType type;
    @TableField(typeHandler = ReconcileSeverityTypeHandler.class)
    private ReconcileSeverity severity;
    private String detail;
    private LocalDateTime checkedAt;
}
