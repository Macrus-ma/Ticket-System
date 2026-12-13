package com.ticket.customize.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.customize.domain.model.RateLimitRule;
import com.ticket.customize.domain.repository.RateLimitRuleRepository;
import com.ticket.customize.infrastructure.persistence.converter.RateLimitRuleConverter;
import com.ticket.customize.infrastructure.persistence.mapper.RateLimitRuleMapper;
import com.ticket.customize.infrastructure.persistence.po.RateLimitRulePO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

import static com.ticket.customize.infrastructure.persistence.converter.RateLimitRuleConverter.ENABLED_VALUE;

/**
 * 限流规则仓储实现。
 */
@Repository
public class RateLimitRuleRepositoryImpl implements RateLimitRuleRepository {

    private final RateLimitRuleMapper rateLimitRuleMapper;
    private final RateLimitRuleConverter rateLimitRuleConverter;

    public RateLimitRuleRepositoryImpl(RateLimitRuleMapper rateLimitRuleMapper, RateLimitRuleConverter rateLimitRuleConverter) {
        this.rateLimitRuleMapper = rateLimitRuleMapper;
        this.rateLimitRuleConverter = rateLimitRuleConverter;
    }

    @Override
    public List<RateLimitRule> findAll() {
        return findRules(false);
    }

    @Override
    public List<RateLimitRule> findEnabled() {
        return findRules(true);
    }

    private List<RateLimitRule> findRules(boolean enabledOnly) {
        LambdaQueryWrapper<RateLimitRulePO> query = Wrappers.<RateLimitRulePO>lambdaQuery().
                eq(enabledOnly, RateLimitRulePO::getEnabled, ENABLED_VALUE).
                orderByAsc(RateLimitRulePO::getPriority, RateLimitRulePO::getId);
        return rateLimitRuleMapper.selectList(query).stream().
                map(rateLimitRuleConverter::toDomain).
                toList();
    }

    @Override
    public Optional<RateLimitRule> findById(Long id) {
        return Optional.ofNullable(rateLimitRuleMapper.selectById(id)).map(rateLimitRuleConverter::toDomain);
    }

    @Override
    public void insert(RateLimitRule rule) {
        rateLimitRuleMapper.insert(rateLimitRuleConverter.toPO(rule));
    }

    @Override
    public void update(RateLimitRule rule) {
        rateLimitRuleMapper.updateById(rateLimitRuleConverter.toPO(rule));
    }

    @Override
    public boolean updateEnabled(Long id, boolean enabled) {
        LambdaUpdateWrapper<RateLimitRulePO> wrapper = Wrappers.<RateLimitRulePO>lambdaUpdate().
                eq(RateLimitRulePO::getId, id).
                set(RateLimitRulePO::getEnabled, enabled ? ENABLED_VALUE : 0);
        return rateLimitRuleMapper.update(null, wrapper) > 0;
    }

    @Override
    public boolean deleteById(Long id) {
        // BasePO 的 @TableLogic 会把 deleteById 翻译成 UPDATE deleted=1，数据保留便于排查
        return rateLimitRuleMapper.deleteById(id) > 0;
    }
}
