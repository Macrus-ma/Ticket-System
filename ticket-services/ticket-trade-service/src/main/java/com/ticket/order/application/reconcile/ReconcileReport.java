package com.ticket.order.application.reconcile;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 一次对账扫描的结果。
 * <p>
 * 统计（按类型/级别聚合）覆盖全部扫描结果，明细最多保留 200 条：
 * 管理端接口不能因为窗口内问题太多返回超大响应，完整历史以落库记录为准。
 * </p>
 */
public record ReconcileReport(
        LocalDateTime from,
        LocalDateTime to,
        LocalDateTime checkedAt,
        long scanned,
        int findingCount,
        boolean persistRequested,
        int persisted,
        Map<String, Integer> countByType,
        Map<String, Integer> countBySeverity,
        List<ReconcileFindingView> findings
) {
}
