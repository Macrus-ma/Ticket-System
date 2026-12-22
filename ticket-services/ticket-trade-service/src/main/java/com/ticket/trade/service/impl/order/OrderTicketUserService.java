package com.ticket.trade.service.impl.order;

import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserBatchQuery;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 购票人归属校验的共用入口：下单准入与库存预占必须基于同一份购票人快照。
 */
@Service
@RequiredArgsConstructor
public class OrderTicketUserService {

    private final UserClient userClient;
    private final MeterRegistry metrics;

    /** 校验购票人全部属于当前用户，避免伪造他人实名信息下单 */
    public List<TicketUserDTO> loadTicketUsers(Long userId, List<Long> ticketUserIds) {
        var query = new TicketUserBatchQuery(userId, ticketUserIds);
        List<TicketUserDTO> selected = RemoteResults.requireSuccess(userClient.batchTicketUsers(query));
        if (selected == null || selected.size() != ticketUserIds.size()) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "用户服务返回的购票人数量不匹配");
        }
        metrics.counter("ticket.order.create.buyer.rows").increment(selected.size());
        // 下游按位置绑定座位，拒绝归属或顺序错误的远程响应。
        for (int index = 0; index < selected.size(); index++) {
            TicketUserDTO buyer = selected.get(index);
            if (!userId.equals(buyer.userId()) || !ticketUserIds.get(index).equals(buyer.id())) {
                throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "用户服务返回的购票人信息不匹配");
            }
        }
        return selected;
    }
}
