package com.ticket.agent.domain.repository;

import com.ticket.agent.domain.model.OperationLog;

import java.util.List;

/**
 * 业务操作日志仓储，供运维助手检索。keyword/level/traceId 均为可选过滤条件。
 */
public interface OperationLogRepository {

    List<OperationLog> search(String keyword, String level, String traceId, int limit);
}
