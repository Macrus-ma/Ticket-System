package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductResult;

/**
 * 批量库存扣减的单条结果：事务内单条业务失败不抛出，事务整体失败才抛异常。
 */
public record StockDeductOutcome(StockDeductResult result, int errorCode, String errorMessage) {

    public static StockDeductOutcome success(StockDeductResult result) {
        return new StockDeductOutcome(result, 0, null);
    }

    public static StockDeductOutcome failure(int errorCode, String errorMessage) {
        return new StockDeductOutcome(null, errorCode, errorMessage);
    }

    public boolean success() {
        return result != null;
    }
}
