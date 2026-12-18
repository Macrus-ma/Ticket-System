package com.ticket.program.application;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;

public interface StockService {

    StockDeductResult deduct(StockDeductRequest request);

    void release(StockReleaseRequest request);

    void confirmSeats(String orderNumber);

    StockDeductResult ticketDeduct(TicketStockDeductRequest request);

    void ticketRelease(TicketStockReleaseRequest request);
}
