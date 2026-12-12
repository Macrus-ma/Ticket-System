package com.ticket.agent.domain.model;

import java.time.LocalDateTime;

/**
 * 运维操作日志。与 MCP 服务共享同一张表，但两个服务各自实现仓储，避免跨服务模块耦合。
 */
public record OperationLog(
        Long id,
        String serviceName,
        String level,
        String logger,
        String traceId,
        Long userId,
        String message,
        LocalDateTime createTime
) {
}
