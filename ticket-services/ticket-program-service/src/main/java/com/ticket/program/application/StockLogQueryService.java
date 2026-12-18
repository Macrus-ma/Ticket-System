package com.ticket.program.application;

import com.ticket.api.program.dto.StockLogDTO;

import java.time.LocalDateTime;
import java.util.List;

public interface StockLogQueryService {

    List<StockLogDTO> listByOrderNumber(String orderNumber);

    List<StockLogDTO> listUnreleased(LocalDateTime through, LocalDateTime afterTime, long afterId);
}
