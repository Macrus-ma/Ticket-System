package com.ticket.program.application;

import com.ticket.api.program.dto.SeatMapDTO;

public interface SeatService {

    SeatMapDTO getSeatMap(Long programId, Long categoryId, Long showTimeId);
}
