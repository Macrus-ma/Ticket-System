package com.ticket.api.program.enums;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;

import java.util.HashSet;
import java.util.List;

/**
 * 选座模式。NONE 表示不选座（按票档余票下单），SPECIFIC 表示指定座位，AUTO 表示由服务端自动配座。
 */
public enum SeatMode {

    /** 不选座：沿用票档库存扣减逻辑 */
    NONE,
    /** 指定座位：客户端提交座位号列表 */
    SPECIFIC,
    /** 自动配座：服务端从未售座位中优先选择同排连续座位 */
    AUTO;

    /** 下单和库存服务都必须遵守同一组选座规则。 */
    public void validateSelection(List<String> seatNos, int quantity) {
        if (this == SPECIFIC) {
            validateSpecifiedSeats(seatNos, quantity);
            return;
        }
        if (seatNos != null && !seatNos.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "只有指定座位模式可以提交座位号");
        }
    }

    private static void validateSpecifiedSeats(List<String> seatNos, int quantity) {
        if (seatNos == null || seatNos.size() != quantity) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "选座数量必须与购票数量一致");
        }
        if (new HashSet<>(seatNos).size() != quantity) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "座位号不能重复");
        }
    }
}
