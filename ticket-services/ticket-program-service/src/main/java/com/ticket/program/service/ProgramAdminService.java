package com.ticket.program.service;

import com.ticket.program.dto.command.ProgramSaveCommand;

public interface ProgramAdminService {

    Long create(ProgramSaveCommand command);

    void update(Long programId, ProgramSaveCommand command);

    void changeStatus(Long programId, Integer status);
}
