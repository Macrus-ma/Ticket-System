package com.ticket.program.service;

import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;

public interface TicketStockService {

    StockDeductResult ticketDeduct(TicketStockDeductRequest request);

    void ticketRelease(TicketStockReleaseRequest request);
}
