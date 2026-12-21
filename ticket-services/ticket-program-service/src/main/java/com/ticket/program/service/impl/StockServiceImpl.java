package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.metrics.StockMetrics;
import com.ticket.program.service.StockService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class StockServiceImpl implements StockService {

    private final StockDbService stockDbService;
    private final StockDeductBatcher stockDeductBatcher;
    private final StockMetrics stockMetrics;

    @Override
    public StockDeductResult deduct(StockDeductRequest request) {
        SeatMode mode = request.seatMode() == null ? SeatMode.NONE : request.seatMode();
        mode.validateSelection(request.seatNos(), request.quantity());
        try {
            StockDeductResult result = mode == SeatMode.NONE && stockDeductBatcher.isEnabled()
                    ? stockDeductBatcher.deduct(request)
                    : stockDbService.deduct(request, mode);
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
    public void release(StockReleaseRequest request) {
        try {
            stockDbService.release(request);
            stockMetrics.countRelease(StockMetrics.RESULT_SUCCESS);
        } catch (RuntimeException e) {
            stockMetrics.countRelease(StockMetrics.RESULT_ERROR);
            throw e;
        }
    }

    @Override
    public void confirmSeats(String orderNumber) {
        stockDbService.confirm(orderNumber);
    }

    @Override
    public StockDeductResult ticketDeduct(TicketStockDeductRequest request) {
        try {
            StockDeductResult result = stockDbService.ticketDeduct(request);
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
            stockDbService.ticketRelease(request);
            stockMetrics.countRelease(StockMetrics.RESULT_SUCCESS);
        } catch (RuntimeException e) {
            stockMetrics.countRelease(StockMetrics.RESULT_ERROR);
            throw e;
        }
    }
}
