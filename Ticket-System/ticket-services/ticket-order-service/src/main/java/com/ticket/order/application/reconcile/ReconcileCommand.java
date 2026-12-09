package com.ticket.order.application.reconcile;

import java.time.LocalDateTime;

/**
 * 对账扫描命令。
 * <p>
 * limit / pageSize / persist 允许为空并用配置默认值兜底：
 * 定时任务走默认值，管理端可以按需显式指定，避免两处各写一套配置解析。
 * </p>
 */
public record ReconcileCommand(
        LocalDateTime from,
        LocalDateTime to,
        Integer maxScanned,
        Integer pageSize,
        boolean persist
) {
}
