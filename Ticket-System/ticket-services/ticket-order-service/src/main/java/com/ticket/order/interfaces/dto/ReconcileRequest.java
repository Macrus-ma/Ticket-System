package com.ticket.order.interfaces.dto;

import java.time.LocalDateTime;

/**
 * 手动对账请求。
 * <p>
 * from / to 用 ISO 字符串接收（支持 2026-12-09T10:00:00 和带时区的 2026-12-09T10:00:00+08:00），
 * 由 Controller 解析并给出可操作的中文报错，避免把解析细节散落到服务层。
 * persist=false 表示只扫描不落库，方便先看问题再决定是否留存。
 * </p>
 */
public record ReconcileRequest(
        String from,
        String to,
        Integer limit,
        Integer pageSize,
        Boolean persist
) {
}
