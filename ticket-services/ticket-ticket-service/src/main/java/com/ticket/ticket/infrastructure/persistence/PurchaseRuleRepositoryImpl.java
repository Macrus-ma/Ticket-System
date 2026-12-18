package com.ticket.ticket.infrastructure.persistence;

import com.ticket.ticket.domain.model.PurchaseRule;
import com.ticket.ticket.domain.repository.PurchaseRuleRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.PurchaseRuleMapper;
import com.ticket.ticket.infrastructure.persistence.po.PurchaseRulePO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class PurchaseRuleRepositoryImpl implements PurchaseRuleRepository {

    private final PurchaseRuleMapper rules;

    public PurchaseRuleRepositoryImpl(PurchaseRuleMapper rules) {
        this.rules = rules;
    }

    @Override
    public Optional<PurchaseRule> findByProgramId(Long programId) {
        return Optional.ofNullable(rules.findByProgramId(programId)).map(this::toDomain);
    }

    @Override
    public List<PurchaseRule> findAll() {
        return rules.findAll().stream().map(this::toDomain).toList();
    }

    @Override
    public void upsert(PurchaseRule rule) {
        rules.upsert(toPO(rule));
    }

    @Override
    public void deleteByProgramId(Long programId) {
        rules.deleteByProgramId(programId);
    }

    private PurchaseRule toDomain(PurchaseRulePO po) {
        return new PurchaseRule(po.getProgramId(), po.getMaxPerAccount(), po.getMaxPerId(),
                po.getVerifyEarlyMinutes(), po.getVerifyLateMinutes());
    }

    private PurchaseRulePO toPO(PurchaseRule rule) {
        PurchaseRulePO po = new PurchaseRulePO();
        po.setProgramId(rule.programId());
        po.setMaxPerAccount(rule.maxPerAccount());
        po.setMaxPerId(rule.maxPerId());
        po.setVerifyEarlyMinutes(rule.verifyEarlyMinutes());
        po.setVerifyLateMinutes(rule.verifyLateMinutes());
        return po;
    }
}
