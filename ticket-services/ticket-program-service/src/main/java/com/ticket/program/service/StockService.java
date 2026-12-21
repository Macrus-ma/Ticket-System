package com.ticket.program.service;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;

public interface StockService {

    StockDeductResult deduct(StockDeductRequest request);

    void release(StockReleaseRequest request);

    void confirmSeats(String orderNumber);
}
