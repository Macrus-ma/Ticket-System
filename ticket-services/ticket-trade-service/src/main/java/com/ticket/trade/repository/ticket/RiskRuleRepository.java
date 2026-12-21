package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.ticket.RiskRule;

import java.util.List;

/**
 * 风控规则仓储。
 */
public interface RiskRuleRepository extends IService<RiskRule> {

    List<RiskRule> findAll();

    List<RiskRule> findEnabled();

    boolean existsByRuleCode(String ruleCode);

    void deleteById(Long id);
}
