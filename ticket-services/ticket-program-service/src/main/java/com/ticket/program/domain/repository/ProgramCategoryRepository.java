package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.ProgramCategory;

import java.util.List;
import java.util.Optional;

/**
 * 节目分类仓储。分类是低频变更的小表，直接查库即可。
 */
public interface ProgramCategoryRepository {

    List<ProgramCategory> findAll();

    Optional<ProgramCategory> findById(Long id);
}
