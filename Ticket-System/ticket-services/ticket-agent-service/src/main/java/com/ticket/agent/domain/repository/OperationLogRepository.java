package com.ticket.agent.domain.repository;

import com.ticket.agent.domain.model.OperationLog;

import java.util.List;

/**
 * 业务操作日志仓储，供运维助手检索。keyword/level/traceId 均为可选过滤条件。
 */
public interface OperationLogRepository {

    List<OperationLog> search(String keyword, String level, String traceId, int limit);

    /**
     * 追加一条操作日志。目前只有 AI 工具调用审计会写，复用运维助手已经在查的表。
     */
    void save(OperationLog operationLog);
}
