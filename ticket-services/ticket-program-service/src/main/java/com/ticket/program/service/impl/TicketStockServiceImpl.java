package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.metrics.StockMetrics;
import com.ticket.program.service.TicketStockService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TicketStockServiceImpl implements TicketStockService {

    private final TicketStockTransaction transaction;
    private final StockMetrics stockMetrics;

    @Override
    public StockDeductResult ticketDeduct(TicketStockDeductRequest request) {
        try {
            StockDeductResult result = transaction.ticketDeduct(request);
            stockMetrics.countDeduct(StockMetrics.RESULT_SUCCESS);
            return result;
        } catch (RuntimeException e) {
            boolean shortage = e instanceof BusinessException business
                    && business.getCode() == ResultCode.STOCK_NOT_ENOUGH.getCode();
            stockMetrics.countDeduct(shortage ? StockMetrics.RESULT_NOT_ENOUGH : StockMetrics.RESULT_ERROR);
            throw e;
        }
    }

    @Override
    public void ticketRelease(TicketStockReleaseRequest request) {
        try {
            transaction.ticketRelease(request);
            stockMetrics.countRelease(StockMetrics.RESULT_SUCCESS);
        } catch (RuntimeException e) {
            stockMetrics.countRelease(StockMetrics.RESULT_ERROR);
            throw e;
        }
    }
}
