package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.RiskRule;
import com.ticket.ticket.domain.repository.RiskRuleRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.RiskRuleMapper;
import com.ticket.ticket.infrastructure.persistence.po.RiskRulePO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class RiskRuleRepositoryImpl implements RiskRuleRepository {

    private final RiskRuleMapper rules;

    public RiskRuleRepositoryImpl(RiskRuleMapper rules) {
        this.rules = rules;
    }

    @Override
    public List<RiskRule> findAll() {
        return rules.selectList(Wrappers.<RiskRulePO>lambdaQuery().
                        orderByAsc(RiskRulePO::getPriority).
                        orderByAsc(RiskRulePO::getId)).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public List<RiskRule> findEnabled() {
        return rules.selectList(Wrappers.<RiskRulePO>lambdaQuery().
                        eq(RiskRulePO::getEnabled, 1).
                        orderByAsc(RiskRulePO::getPriority).
                        orderByAsc(RiskRulePO::getId)).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public Optional<RiskRule> findById(Long id) {
        return Optional.ofNullable(rules.selectById(id)).map(this::toDomain);
    }

    @Override
    public boolean existsByRuleCode(String ruleCode) {
        return rules.selectCount(Wrappers.<RiskRulePO>lambdaQuery().
                eq(RiskRulePO::getRuleCode, ruleCode)) > 0;
    }

    @Override
    public void insert(RiskRule rule) {
        RiskRulePO po = toPO(rule);
        if (po.getId() == null) {
            po.setId(SnowflakeIdGenerator.getInstance().nextId());
        }
        rules.insert(po);
    }

    @Override
    public void update(RiskRule rule) {
        rules.updateById(toPO(rule));
    }

    @Override
    public void deleteById(Long id) {
        rules.physicalDelete(id);
    }

    private RiskRulePO toPO(RiskRule rule) {
        RiskRulePO po = new RiskRulePO();
        po.setId(rule.id());
        po.setRuleCode(rule.ruleCode());
        po.setRuleName(rule.ruleName());
        po.setRuleType(rule.ruleType());
        po.setParamsJson(rule.paramsJson());
        po.setAction(rule.action());
        po.setPriority(rule.priority());
        po.setEnabled(Boolean.TRUE.equals(rule.enabled()) ? 1 : 0);
        po.setDescription(rule.description());
        return po;
    }

    private RiskRule toDomain(RiskRulePO po) {
        return new RiskRule(po.getId(), po.getRuleCode(), po.getRuleName(), po.getRuleType(), po.getParamsJson(),
                po.getAction(), po.getPriority(), po.getEnabled() != null && po.getEnabled() == 1,
                po.getDescription());
    }
}
