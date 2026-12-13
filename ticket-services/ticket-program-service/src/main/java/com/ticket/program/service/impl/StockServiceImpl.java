package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.application.StockDbService;
import com.ticket.program.infrastructure.metrics.StockMetrics;
import com.ticket.program.service.StockService;
import org.springframework.stereotype.Service;

@Service
public class StockServiceImpl implements StockService {

    private final StockDbService stock;
    private final StockMetrics stockMetrics;

    public StockServiceImpl(StockDbService stock, StockMetrics stockMetrics) {
        this.stock = stock;
        this.stockMetrics = stockMetrics;
    }

    @Override
    public StockDeductResult deduct(StockDeductRequest request) {
        SeatMode mode = request.seatMode() == null ? SeatMode.NONE : request.seatMode();
        validateSeatRequest(request, mode);
        try {
            StockDeductResult result = stock.deduct(request, mode);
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

    /**
     * 选座相关的跨字段规则。字段级约束（节目/票档/数量/订单号非空与数量范围）已由入口 {@code @Valid} 校验，
     * 这里只校验字段之间的关系，不重复判空。
     */
    private void validateSeatRequest(StockDeductRequest request, SeatMode seatMode) {
        if (seatMode != SeatMode.SPECIFIC) {
            return;
        }
        if (request.seatNos() == null || request.seatNos().size() != request.quantity()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "选座数量与购票数量不一致");
        }
        if (request.seatNos().stream().distinct().count() != request.quantity()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "座位号不能重复");
        }
    }
}
