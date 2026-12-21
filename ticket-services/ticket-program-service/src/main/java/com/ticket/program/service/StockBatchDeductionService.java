package com.ticket.program.service;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.program.dto.StockDeductOutcome;

import java.util.List;

public interface StockBatchDeductionService {

    /** 仅接收同一票档、订单号已去重的无座请求，按请求顺序返回各订单结果。 */
    List<StockDeductOutcome> deductBatch(List<StockDeductRequest> requests, SeatMode mode);
}
