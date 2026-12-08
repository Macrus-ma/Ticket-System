package com.ticket.customize.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.customize.domain.model.RateLimitRule;
import com.ticket.customize.domain.repository.RateLimitRuleRepository;
import com.ticket.customize.infrastructure.persistence.mapper.RateLimitRuleMapper;
import com.ticket.customize.infrastructure.persistence.po.RateLimitRulePO;
import org.springframework.stereotype.Repository;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * 限流规则仓储实现。PO ↔ 领域模型的转换集中在这里，避免路径分隔符等存储细节泄漏到应用层。
 */
@Repository
public class RateLimitRuleRepositoryImpl implements RateLimitRuleRepository {

    /** 兼容换行和逗号两种分隔方式：种子数据 / 早期手工数据可能是逗号分隔 */
    private static final String PATH_SEPARATOR_REGEX = "[,\\n]";

    /** 写回数据库时统一用换行，方便在数据库客户端里逐行阅读路径 */
    private static final String PATH_JOINER = "\n";

    private static final int ENABLED_VALUE = 1;

    private final RateLimitRuleMapper rateLimitRuleMapper;

    public RateLimitRuleRepositoryImpl(RateLimitRuleMapper rateLimitRuleMapper) {
        this.rateLimitRuleMapper = rateLimitRuleMapper;
    }

    @Override
    public List<RateLimitRule> findAll() {
        return rateLimitRuleMapper.selectList(Wrappers.<RateLimitRulePO>lambdaQuery()
                        .orderByAsc(RateLimitRulePO::getPriority)
                        .orderByAsc(RateLimitRulePO::getId))
                .stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public List<RateLimitRule> findEnabled() {
        return rateLimitRuleMapper.selectList(Wrappers.<RateLimitRulePO>lambdaQuery()
                        .eq(RateLimitRulePO::getEnabled, ENABLED_VALUE)
                        .orderByAsc(RateLimitRulePO::getPriority)
                        .orderByAsc(RateLimitRulePO::getId))
                .stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public Optional<RateLimitRule> findById(Long id) {
        return Optional.ofNullable(rateLimitRuleMapper.selectById(id)).map(this::toDomain);
    }

    @Override
    public Optional<RateLimitRule> findByName(String name) {
        LambdaQueryWrapper<RateLimitRulePO> wrapper = Wrappers.<RateLimitRulePO>lambdaQuery()
                .eq(RateLimitRulePO::getName, name);
        return Optional.ofNullable(rateLimitRuleMapper.selectOne(wrapper)).map(this::toDomain);
    }

    @Override
    public void insert(RateLimitRule rule) {
        rateLimitRuleMapper.insert(toPO(rule));
    }

    @Override
    public void update(RateLimitRule rule) {
        rateLimitRuleMapper.updateById(toPO(rule));
    }

    @Override
    public boolean updateEnabled(Long id, boolean enabled) {
        LambdaUpdateWrapper<RateLimitRulePO> wrapper = Wrappers.<RateLimitRulePO>lambdaUpdate()
                .eq(RateLimitRulePO::getId, id)
                .set(RateLimitRulePO::getEnabled, enabled ? ENABLED_VALUE : 0);
        return rateLimitRuleMapper.update(null, wrapper) > 0;
    }

    @Override
    public boolean deleteById(Long id) {
        // BasePO 的 @TableLogic 会把 deleteById 翻译成 UPDATE deleted=1，数据保留便于排查
        return rateLimitRuleMapper.deleteById(id) > 0;
    }

    private RateLimitRule toDomain(RateLimitRulePO po) {
        return new RateLimitRule(
                po.getId(),
                po.getName(),
                splitPaths(po.getPaths()),
                po.getDimension(),
                po.getLimitCount() == null ? 0 : po.getLimitCount(),
                po.getWindowSeconds() == null ? 0L : po.getWindowSeconds().longValue(),
                po.getPriority() == null ? 0 : po.getPriority(),
                po.getEnabled() != null && po.getEnabled() == ENABLED_VALUE
        );
    }

    private RateLimitRulePO toPO(RateLimitRule rule) {
        RateLimitRulePO po = new RateLimitRulePO();
        po.setId(rule.id());
        po.setName(rule.name());
        po.setPaths(String.join(PATH_JOINER, rule.paths()));
        po.setDimension(rule.dimension());
        po.setLimitCount(rule.limit());
        po.setWindowSeconds(Math.toIntExact(rule.windowSeconds()));
        po.setPriority(rule.priority());
        po.setEnabled(rule.enabled() ? ENABLED_VALUE : 0);
        return po;
    }

    private List<String> splitPaths(String paths) {
        if (paths == null || paths.isBlank()) {
            return List.of();
        }
        return Arrays.stream(paths.split(PATH_SEPARATOR_REGEX))
                .map(String::trim)
                .filter(path -> !path.isEmpty())
                .toList();
    }
}
