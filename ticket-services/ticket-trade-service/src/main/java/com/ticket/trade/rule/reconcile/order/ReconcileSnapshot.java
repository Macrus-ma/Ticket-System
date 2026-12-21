package com.ticket.trade.rule.reconcile.order;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.program.dto.StockLogDTO;

import java.math.BigDecimal;
import java.util.List;

/**
 * 对账快照：把「订单 + 库存流水 + 支付单 + 退款单」三侧视图压成一个不可变输入。
 * <p>
 * available 标记与数据本身分开，因为对账必须区分两种“空”：
 * <ul>
 *     <li>查询成功但没有数据（例如没有支付单）→ 可以下确定结论 PAY_BILL_MISSING；</li>
 *     <li>依赖服务调用失败 → 数据不可用，只能 UNKNOWN，不能误判为缺数据。</li>
 * </ul>
 * 这也是分类器保持纯函数的关键：它不碰 Feign、不碰数据库，只消费这个快照。
 * </p>
 */
public record ReconcileSnapshot(
        String orderNumber,
        Integer orderStatus,
        BigDecimal totalAmount,
        List<StockLogDTO> stockLogs,
        boolean stockLogsAvailable,
        PayBillDTO payBill,
        boolean payBillAvailable,
        RefundBillDTO refundBill,
        boolean refundBillAvailable
) {
}
