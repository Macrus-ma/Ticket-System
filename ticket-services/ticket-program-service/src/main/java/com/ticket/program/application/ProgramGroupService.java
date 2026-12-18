package com.ticket.program.application;

import com.ticket.api.program.dto.ProgramGroupDTO;
import com.ticket.program.application.command.ProgramGroupSaveCommand;

import java.util.List;

public interface ProgramGroupService {

    List<ProgramGroupDTO> listEnabledGroups();

    Long create(ProgramGroupSaveCommand command);

    void update(Long groupId, ProgramGroupSaveCommand command);

    void changeStatus(Long groupId, Integer status);

    void delete(Long groupId);
}
