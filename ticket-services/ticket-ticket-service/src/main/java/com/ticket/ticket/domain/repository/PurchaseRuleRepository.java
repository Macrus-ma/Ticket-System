package com.ticket.ticket.domain.repository;

import com.ticket.ticket.domain.model.PurchaseRule;

import java.util.List;
import java.util.Optional;

/**
 * 节目级购票/核销规则覆盖仓储。
 */
public interface PurchaseRuleRepository {

    Optional<PurchaseRule> findByProgramId(Long programId);

    List<PurchaseRule> findAll();

    void upsert(PurchaseRule rule);

    void deleteByProgramId(Long programId);
}
