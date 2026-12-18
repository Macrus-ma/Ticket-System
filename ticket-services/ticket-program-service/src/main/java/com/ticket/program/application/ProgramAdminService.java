package com.ticket.program.application;

import com.ticket.program.application.command.ProgramSaveCommand;

public interface ProgramAdminService {

    Long create(ProgramSaveCommand command);

    void update(Long programId, ProgramSaveCommand command);

    void changeStatus(Long programId, Integer status);
}
