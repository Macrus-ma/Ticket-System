package com.ticket.customize.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.customize.application.command.RateLimitRuleCommand;
import com.ticket.customize.domain.model.RateLimitRule;
import com.ticket.customize.domain.repository.RateLimitRuleRepository;
import com.ticket.customize.infrastructure.cache.RateLimitRuleRedisPublisher;
import com.ticket.customize.application.RateLimitRuleService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 限流规则管理用例：列表 / 新增 / 编辑 / 删除 / 启停。
 * <p>
 * 写库成功后立即全量重建 Redis，网关轮询到版本号变化就会热加载，规则变更不需要重启网关。
 * </p>
 * <p>
 * 这里刻意不加 {@code @Transactional}：每条用例只写一张表，不需要事务保证原子性；
 * 而「写库成功后再同步 Redis」要求同步发生在数据库提交之后，如果放在事务里同步，
 * 事务后续回滚就会留下 Redis 有、数据库没有的脏规则。单条写语句在无事务时自动提交，
 * 语义正好是「DB 先落盘，再写缓存」。
 * </p>
 */
@Service
public class RateLimitRuleServiceImpl implements RateLimitRuleService {

    /** 与 d_rate_limit_rule.paths VARCHAR(1000) 对齐，提前拦截，避免数据库截断/报错 */
    private static final int MAX_PATHS_TOTAL_LENGTH = 1000;

    /** 未指定优先级时的默认值，与 DDL 默认值保持一致 */
    private static final int DEFAULT_PRIORITY = 100;

    private final RateLimitRuleRepository rateLimitRuleRepository;
    private final RateLimitRuleRedisPublisher rateLimitRuleRedisPublisher;

    public RateLimitRuleServiceImpl(RateLimitRuleRepository rateLimitRuleRepository,
                                           RateLimitRuleRedisPublisher rateLimitRuleRedisPublisher) {
        this.rateLimitRuleRepository = rateLimitRuleRepository;
        this.rateLimitRuleRedisPublisher = rateLimitRuleRedisPublisher;
    }

    /** 管理端列表：含停用规则，按 priority 升序，便于运营对照网关匹配顺序 */
    @Override
    public List<RateLimitRule> listRules() {
        return rateLimitRuleRepository.findAll();
    }

    @Override
    public Long create(RateLimitRuleCommand command) {
        // 新增时未指定 enabled 默认启用，与 DDL 默认值保持一致
        RateLimitRule rule = buildRule(SnowflakeIdGenerator.getInstance().nextId(), command, true);
        saveRule(rule, () -> rateLimitRuleRepository.insert(rule));
        rateLimitRuleRedisPublisher.rebuildAll();
        return rule.id();
    }

    @Override
    public void update(Long id, RateLimitRuleCommand command) {
        RateLimitRule existing = requireRule(id);
        // 编辑未传 enabled 时沿用原状态，避免「改个限额顺手把规则启停状态改了」
        RateLimitRule updated = buildRule(id, command, existing.enabled());
        saveRule(updated, () -> rateLimitRuleRepository.update(updated));
        rateLimitRuleRedisPublisher.rebuildAll();
    }

    @Override
    public void delete(Long id) {
        if (!rateLimitRuleRepository.deleteById(id)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "限流规则不存在");
        }
        rateLimitRuleRedisPublisher.rebuildAll();
    }

    /**
     * 启用/停用。停用规则会从 Redis 中移除（网关回退到剩余启用规则或 yml 静态规则），
     * 而不是在网关侧再维护一个停用标记，避免两处状态不一致。
     * 直接用 UPDATE 的影响行数判断规则是否存在，省掉一次冗余的 findById。
     */
    @Override
    public void changeEnabled(Long id, boolean enabled) {
        if (!rateLimitRuleRepository.updateEnabled(id, enabled)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "限流规则不存在");
        }
        rateLimitRuleRedisPublisher.rebuildAll();
    }

    private void saveRule(RateLimitRule rule, Runnable save) {
        try {
            save.run();
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.CONFLICT, "规则名已存在（含已删除规则）：" + rule.name());
        }
    }

    private RateLimitRule buildRule(Long id, RateLimitRuleCommand command, boolean fallbackEnabled) {
        List<String> paths = normalizePaths(command.paths());
        String dimension = normalizeDimension(command.dimension());
        int priority = Objects.requireNonNullElse(command.priority(), DEFAULT_PRIORITY);
        boolean enabled = Objects.requireNonNullElse(command.enabled(), fallbackEnabled);
        return new RateLimitRule(id, command.name().trim(), paths, dimension, command.limit(),
                command.windowSeconds(), priority, enabled);
    }

    /**
     * 路径规范化：去空白、去重、校验前缀与总长度。
     * 网关用 AntPathMatcher 匹配请求的绝对路径，不以 / 开头的规则永远匹配不到，属于无效配置，提前拒绝。
     */
    private List<String> normalizePaths(List<String> rawPaths) {
        Set<String> paths = new LinkedHashSet<>();
        for (String rawPath : rawPaths) {
            String path = rawPath.trim();
            if (!path.startsWith("/")) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "Ant 路径必须以 / 开头：" + path);
            }
            paths.add(path);
        }
        int totalLength = paths.stream().mapToInt(String::length).sum() + paths.size() - 1;
        if (totalLength > MAX_PATHS_TOTAL_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_INVALID,
                    "Ant 路径总长度不能超过 " + MAX_PATHS_TOTAL_LENGTH + " 个字符");
        }
        return List.copyOf(paths);
    }

    private String normalizeDimension(String dimension) {
        String normalized = dimension.trim().toUpperCase(Locale.ROOT);
        if (!RateLimitRule.SUPPORTED_DIMENSIONS.contains(normalized)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "限流维度只支持 USER / IP / AUTO");
        }
        return normalized;
    }

    private RateLimitRule requireRule(Long id) {
        return rateLimitRuleRepository.findById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "限流规则不存在"));
    }
}
