package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.trade.entity.ticket.RiskRule;
import com.ticket.trade.mapper.ticket.RiskRuleMapper;
import com.ticket.trade.repository.ticket.RiskRuleRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.concurrent.TimeUnit;

@Repository
public class RiskRuleRepositoryImpl extends ServiceImpl<RiskRuleMapper, RiskRule> implements RiskRuleRepository {

    private static final long ENABLED_CACHE_TTL_NANOS = TimeUnit.SECONDS.toNanos(1);

    // 管理端修改会主动失效；多实例部署时其他实例最多延迟 1 秒看到规则变更。
    private volatile CachedRules enabledCache;

    @Override
    public List<RiskRule> findAll() {
        return baseMapper.selectList(Wrappers.<RiskRule>lambdaQuery().
                orderByAsc(RiskRule::getPriority).
                orderByAsc(RiskRule::getId));
    }

    @Override
    public List<RiskRule> findEnabled() {
        long now = System.nanoTime();
        CachedRules cached = enabledCache;
        if (cached != null && now < cached.expiresAtNanos()) {
            return cached.rules();
        }
        List<RiskRule> loaded = baseMapper.selectList(Wrappers.<RiskRule>lambdaQuery().
                eq(RiskRule::getEnabled, true).
                orderByAsc(RiskRule::getPriority).
                orderByAsc(RiskRule::getId));
        enabledCache = new CachedRules(loaded, now + ENABLED_CACHE_TTL_NANOS);
        return loaded;
    }

    @Override
    public boolean existsByRuleCode(String ruleCode) {
        return baseMapper.selectCount(Wrappers.<RiskRule>lambdaQuery().
                eq(RiskRule::getRuleCode, ruleCode)) > 0;
    }

    @Override
    public boolean save(RiskRule entity) {
        boolean saved = baseMapper.insert(entity) > 0;
        if (saved) {
            enabledCache = null;
        }
        return saved;
    }

    @Override
    public boolean updateById(RiskRule entity) {
        boolean updated = baseMapper.updateById(entity) > 0;
        if (updated) {
            enabledCache = null;
        }
        return updated;
    }

    @Override
    public void deleteById(Long id) {
        baseMapper.physicalDelete(id);
        enabledCache = null;
    }

    private record CachedRules(List<RiskRule> rules, long expiresAtNanos) {
    }
}
