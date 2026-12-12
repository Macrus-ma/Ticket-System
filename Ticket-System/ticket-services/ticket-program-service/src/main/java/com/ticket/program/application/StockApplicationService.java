package com.ticket.program.application;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.domain.service.StockDomainService;
import com.ticket.program.infrastructure.metrics.StockMetrics;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class StockApplicationService {

    private final StockDbService stock;
    private final StockMetrics stockMetrics;
    private final StockDomainService validation = new StockDomainService();

    public StockApplicationService(StockDbService stock, StockMetrics stockMetrics) {
        this.stock = stock;
        this.stockMetrics = stockMetrics;
    }

    public StockDeductResult deduct(StockDeductRequest request) {
        SeatMode mode = request.seatMode() == null ? SeatMode.NONE : request.seatMode();
        validation.validateDeduct(request.programId(), request.categoryId(), request.quantity(), request.orderNumber());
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

    public void release(StockReleaseRequest request) {
        validation.validateRelease(request.programId(), request.categoryId(), request.quantity(), request.orderNumber());
        try {
            stock.release(request);
            stockMetrics.countRelease(StockMetrics.RESULT_SUCCESS);
        } catch (RuntimeException e) {
            stockMetrics.countRelease(StockMetrics.RESULT_ERROR);
            throw e;
        }
    }

    public void confirmSeats(String orderNumber) {
        stock.confirm(orderNumber);
    }

    private void validateSeatRequest(StockDeductRequest request, SeatMode seatMode) {
        if (seatMode == SeatMode.NONE) {
            return;
        }
        if (seatMode == SeatMode.SPECIFIC) {
            if (request.seatNos() == null || request.seatNos().size() != request.quantity()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "选座数量与购票数量不一致");
            }
            if (request.seatNos().stream().distinct().count() != request.seatNos().size()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "座位号不能重复");
            }
        }
        if (seatMode == SeatMode.AUTO && (request.quantity() == null || request.quantity() < 1)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "自动配座数量必须大于 0");
        }
    }

}
