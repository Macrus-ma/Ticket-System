package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.common.core.api.PageResult;
import com.ticket.trade.dto.ticket.RiskDecisionQuery;
import com.ticket.trade.entity.ticket.RiskDecisionLog;

import java.time.LocalDateTime;

/**
 * 风控决策审计仓储。
 */
public interface RiskDecisionRepository extends IService<RiskDecisionLog> {

    int countByClientIpSince(String clientIp, LocalDateTime since);

    /** 同一设备在窗口内关联的不同账号数（包含当前账号） */
    int countDistinctUsersByDeviceSince(String deviceHash, Long currentUserId, LocalDateTime since);

    PageResult<RiskDecisionLog> page(RiskDecisionQuery query, int page, int size);
}
