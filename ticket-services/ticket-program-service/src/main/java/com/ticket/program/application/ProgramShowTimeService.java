package com.ticket.program.application;

import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.program.application.command.ProgramShowTimeSaveCommand;

import java.util.List;

public interface ProgramShowTimeService {

    List<ShowTimeDTO> listEnabledShowTimes(Long programId);

    Long create(Long programId, ProgramShowTimeSaveCommand command);

    void update(Long showTimeId, ProgramShowTimeSaveCommand command);

    void delete(Long showTimeId);
}
