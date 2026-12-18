package com.ticket.agent.domain.tool;

import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;

import java.util.ArrayList;
import java.util.List;

/** 只接受唯一匹配的实名购票人，按用户给出的顺序提交。 */
public final class TicketUserSelection {

    private TicketUserSelection() {
    }

    public static List<Long> resolve(List<TicketUserDTO> users, String names, int quantity) {
        if (names == null || names.isBlank()) {
            if (quantity == 1 && users.size() == 1) {
                return List.of(users.getFirst().id());
            }
            throw new BusinessException(ResultCode.PARAM_ERROR, "请为每张票指定一位购票人的完整姓名。");
        }
        String[] requested = names.split("[,，、]", -1);
        if (requested.length != quantity) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人数与票数不符，请用逗号分隔每位购票人的完整姓名。");
        }
        List<Long> ids = new ArrayList<>(quantity);
        for (String raw : requested) {
            String name = raw.strip();
            List<TicketUserDTO> matches = users.stream().filter(user -> name.equals(user.name())).toList();
            if (name.isEmpty() || matches.isEmpty()) {
                throw new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "未找到对应购票人，请核对完整姓名。");
            }
            if (matches.size() > 1) {
                throw new BusinessException(ResultCode.CONFLICT, "存在同名购票人，请到节目详情页手动选择。");
            }
            Long id = matches.getFirst().id();
            if (ids.contains(id)) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "每张票须对应不同的购票人。");
            }
            ids.add(id);
        }
        return List.copyOf(ids);
    }
}
