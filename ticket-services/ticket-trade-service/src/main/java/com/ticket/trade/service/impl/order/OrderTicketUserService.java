package com.ticket.trade.service.impl.order;

import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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
        List<TicketUserDTO> owned = Objects.requireNonNull(RemoteResults.requireSuccess(userClient.listTicketUsers(userId)),
                "用户服务成功响应缺少购票人列表");
        metrics.counter("ticket.order.create.buyer.rows").increment(owned.size());
        if (owned.isEmpty()) {
            throw new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "请先添加购票人");
        }
        List<TicketUserDTO> selected = new ArrayList<>(ticketUserIds.size());
        for (Long ticketUserId : ticketUserIds) {
            TicketUserDTO matched = owned.stream().
                    filter(dto -> dto.id().equals(ticketUserId)).
                    findFirst().
                    orElseThrow(() -> new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "存在不属于当前用户的购票人"));
            selected.add(matched);
        }
        return selected;
    }
}
