package com.ticket.program.application;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.program.domain.model.Program;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface ProgramSearchService {

    Optional<PageResult<ProgramDTO>> search(Long cityId, Long categoryId, String keyword, Integer page, Integer size, String sort);

    Optional<List<ProgramDTO>> searchOnSaleAndUpcoming(Long cityId, String keyword, Integer page, Integer size);

    int reindexAll();

    void indexProgram(Program program);

    void indexProgramById(Long programId);

    Map<String, Object> status();
}
