package com.ticket.ticket.domain.repository;

import com.ticket.common.core.api.PageResult;
import com.ticket.ticket.domain.model.RiskDecisionLog;
import com.ticket.ticket.domain.model.RiskDecisionQuery;

import java.time.LocalDateTime;

/**
 * 风控决策审计仓储。
 */
public interface RiskDecisionRepository {

    void insert(RiskDecisionLog log);

    int countByClientIpSince(String clientIp, LocalDateTime since);

    /** 同一设备在窗口内关联的不同账号数（包含当前账号） */
    int countDistinctUsersByDeviceSince(String deviceHash, Long currentUserId, LocalDateTime since);

    PageResult<RiskDecisionLog> page(RiskDecisionQuery query, int page, int size);
}
