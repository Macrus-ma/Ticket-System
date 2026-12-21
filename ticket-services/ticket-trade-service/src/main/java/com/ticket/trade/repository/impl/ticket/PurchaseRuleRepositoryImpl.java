package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.trade.entity.ticket.PurchaseRule;
import com.ticket.trade.mapper.ticket.PurchaseRuleMapper;
import com.ticket.trade.repository.ticket.PurchaseRuleRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Repository
public class PurchaseRuleRepositoryImpl extends ServiceImpl<PurchaseRuleMapper, PurchaseRule>
        implements PurchaseRuleRepository {

    private static final long CACHE_TTL_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final int MAX_CACHED_PROGRAMS = 10_000;

    // 管理端修改会主动失效；多实例部署时其他实例最多延迟 1 秒看到规则变更。
    private final ConcurrentHashMap<Long, CachedRule> cachedByProgram = new ConcurrentHashMap<>();

    @Override
    public Optional<PurchaseRule> findByProgramId(Long programId) {
        long now = System.nanoTime();
        CachedRule cached = cachedByProgram.get(programId);
        if (cached != null && now < cached.expiresAtNanos()) {
            return cached.rule();
        }
        Optional<PurchaseRule> loaded = Optional.ofNullable(baseMapper.findByProgramId(programId));
        if (cachedByProgram.size() < MAX_CACHED_PROGRAMS || cachedByProgram.containsKey(programId)) {
            cachedByProgram.put(programId, new CachedRule(loaded, now + CACHE_TTL_NANOS));
        }
        return loaded;
    }

    @Override
    public List<PurchaseRule> findAll() {
        return baseMapper.findAll();
    }

    @Override
    public void upsert(PurchaseRule rule) {
        baseMapper.upsert(rule);
        cachedByProgram.remove(rule.getProgramId());
    }

    @Override
    public void deleteByProgramId(Long programId) {
        baseMapper.deleteByProgramId(programId);
        cachedByProgram.remove(programId);
    }

    private record CachedRule(Optional<PurchaseRule> rule, long expiresAtNanos) {
    }
}
