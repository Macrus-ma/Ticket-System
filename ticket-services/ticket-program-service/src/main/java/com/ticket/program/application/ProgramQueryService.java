package com.ticket.program.application;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.program.domain.model.ProgramCategory;

import java.util.List;

public interface ProgramQueryService {

    PageResult<ProgramDTO> pagePrograms(Long cityId, Long categoryId, String keyword, Integer page, Integer size, String sort);

    ProgramDTO getProgramDetail(Long programId);

    List<TicketCategoryDTO> listTicketCategories(Long programId);

    List<TicketCategoryDTO> listTicketCategories(Long programId, Long showTimeId);

    List<ProgramCategory> listProgramCategories();

    List<ProgramDTO> searchPrograms(Long cityId, String keyword, Integer page, Integer size);
}
