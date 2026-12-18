package com.ticket.ticket.infrastructure.persistence;

import com.ticket.ticket.domain.model.PurchaseRule;
import com.ticket.ticket.domain.repository.PurchaseRuleRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.PurchaseRuleMapper;
import com.ticket.ticket.infrastructure.persistence.po.PurchaseRulePO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Repository
public class PurchaseRuleRepositoryImpl implements PurchaseRuleRepository {

    private static final long CACHE_TTL_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final int MAX_CACHED_PROGRAMS = 10_000;

    private final PurchaseRuleMapper rules;
    // 管理端修改会主动失效；多实例部署时其他实例最多延迟 1 秒看到规则变更。
    private final ConcurrentHashMap<Long, CachedRule> cachedByProgram = new ConcurrentHashMap<>();

    public PurchaseRuleRepositoryImpl(PurchaseRuleMapper rules) {
        this.rules = rules;
    }

    @Override
    public Optional<PurchaseRule> findByProgramId(Long programId) {
        long now = System.nanoTime();
        CachedRule cached = cachedByProgram.get(programId);
        if (cached != null && now < cached.expiresAtNanos()) {
            return cached.rule();
        }
        Optional<PurchaseRule> loaded = Optional.ofNullable(rules.findByProgramId(programId)).map(this::toDomain);
        if (cachedByProgram.size() < MAX_CACHED_PROGRAMS || cachedByProgram.containsKey(programId)) {
            cachedByProgram.put(programId, new CachedRule(loaded, now + CACHE_TTL_NANOS));
        }
        return loaded;
    }

    @Override
    public List<PurchaseRule> findAll() {
        return rules.findAll().stream().map(this::toDomain).toList();
    }

    @Override
    public void upsert(PurchaseRule rule) {
        rules.upsert(toPO(rule));
        cachedByProgram.remove(rule.programId());
    }

    @Override
    public void deleteByProgramId(Long programId) {
        rules.deleteByProgramId(programId);
        cachedByProgram.remove(programId);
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

    private record CachedRule(Optional<PurchaseRule> rule, long expiresAtNanos) {
    }
}
