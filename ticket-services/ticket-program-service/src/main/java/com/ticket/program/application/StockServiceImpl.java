package com.ticket.program.application;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.application.StockDeductBatcher;
import com.ticket.program.application.StockDbService;
import com.ticket.program.infrastructure.metrics.StockMetrics;
import com.ticket.program.application.StockService;
import org.springframework.stereotype.Service;

@Service
public class StockServiceImpl implements StockService {

    private final StockDbService stock;
    private final StockDeductBatcher stockDeductBatcher;
    private final StockMetrics stockMetrics;

    public StockServiceImpl(StockDbService stock, StockDeductBatcher stockDeductBatcher,
                            StockMetrics stockMetrics) {
        this.stock = stock;
        this.stockDeductBatcher = stockDeductBatcher;
        this.stockMetrics = stockMetrics;
    }

    @Override
    public StockDeductResult deduct(StockDeductRequest request) {
        SeatMode mode = request.seatMode() == null ? SeatMode.NONE : request.seatMode();
        mode.validateSelection(request.seatNos(), request.quantity());
        try {
            StockDeductResult result = mode == SeatMode.NONE && stockDeductBatcher.isEnabled()
                    ? stockDeductBatcher.deduct(request)
                    : stock.deduct(request, mode);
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
            stock.release(request);
            stockMetrics.countRelease(StockMetrics.RESULT_SUCCESS);
        } catch (RuntimeException e) {
            stockMetrics.countRelease(StockMetrics.RESULT_ERROR);
            throw e;
        }
    }

    @Override
    public void confirmSeats(String orderNumber) {
        stock.confirm(orderNumber);
    }

    @Override
    public StockDeductResult ticketDeduct(TicketStockDeductRequest request) {
        try {
            StockDeductResult result = stock.ticketDeduct(request);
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
            stock.ticketRelease(request);
            stockMetrics.countRelease(StockMetrics.RESULT_SUCCESS);
        } catch (RuntimeException e) {
            stockMetrics.countRelease(StockMetrics.RESULT_ERROR);
            throw e;
        }
    }
}
