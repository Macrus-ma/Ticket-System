package com.ticket.ticket.domain.repository;

import com.ticket.ticket.domain.model.RiskRule;

import java.util.List;
import java.util.Optional;

/**
 * 风控规则仓储。
 */
public interface RiskRuleRepository {

    List<RiskRule> findAll();

    List<RiskRule> findEnabled();

    Optional<RiskRule> findById(Long id);

    boolean existsByRuleCode(String ruleCode);

    void insert(RiskRule rule);

    void update(RiskRule rule);

    void deleteById(Long id);
}
