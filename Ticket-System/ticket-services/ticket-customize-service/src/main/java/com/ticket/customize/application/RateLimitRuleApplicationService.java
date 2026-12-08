package com.ticket.customize.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.customize.application.command.RateLimitRuleCommand;
import com.ticket.customize.domain.model.RateLimitRule;
import com.ticket.customize.domain.repository.RateLimitRuleRepository;
import com.ticket.customize.infrastructure.cache.RateLimitRuleRedisPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
public class RateLimitRuleApplicationService {

    private static final Logger log = LoggerFactory.getLogger(RateLimitRuleApplicationService.class);

    /** 与 d_rate_limit_rule.paths VARCHAR(1000) 对齐，提前拦截，避免数据库截断/报错 */
    private static final int MAX_PATHS_TOTAL_LENGTH = 1000;

    private static final int MAX_NAME_LENGTH = 64;

    /** 未指定优先级时的默认值，与 DDL 默认值保持一致 */
    private static final int DEFAULT_PRIORITY = 100;

    private final RateLimitRuleRepository rateLimitRuleRepository;
    private final RateLimitRuleRedisPublisher rateLimitRuleRedisPublisher;

    public RateLimitRuleApplicationService(RateLimitRuleRepository rateLimitRuleRepository,
                                           RateLimitRuleRedisPublisher rateLimitRuleRedisPublisher) {
        this.rateLimitRuleRepository = rateLimitRuleRepository;
        this.rateLimitRuleRedisPublisher = rateLimitRuleRedisPublisher;
    }

    /** 管理端列表：含停用规则，按 priority 升序，便于运营对照网关匹配顺序 */
    public List<RateLimitRule> listRules() {
        return rateLimitRuleRepository.findAll();
    }

    public Long create(RateLimitRuleCommand command) {
        String name = normalizeName(command);
        if (rateLimitRuleRepository.findByName(name).isPresent()) {
            throw new BusinessException(ResultCode.CONFLICT, "规则名已存在：" + name);
        }
        // 新增时未指定 enabled 默认启用，与 DDL 默认值保持一致
        RateLimitRule rule = buildRule(SnowflakeIdGenerator.getInstance().nextId(), name, command, true);
        try {
            rateLimitRuleRepository.insert(rule);
        } catch (DuplicateKeyException e) {
            // 并发新增同名规则时唯一键兜底；逻辑删除的旧规则也占用名字，所以提示里说明这一点
            throw new BusinessException(ResultCode.CONFLICT, "规则名已存在（含已删除规则）：" + name);
        }
        rebuildCache();
        return rule.id();
    }

    public void update(Long id, RateLimitRuleCommand command) {
        RateLimitRule existing = requireRule(id);
        String name = normalizeName(command);
        if (!existing.name().equals(name)) {
            rateLimitRuleRepository.findByName(name).ifPresent(found -> {
                if (!found.id().equals(id)) {
                    throw new BusinessException(ResultCode.CONFLICT, "规则名已存在：" + name);
                }
            });
        }
        // 编辑未传 enabled 时沿用原状态，避免「改个限额顺手把规则启停状态改了」
        RateLimitRule updated = buildRule(id, name, command, existing.enabled());
        try {
            rateLimitRuleRepository.update(updated);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.CONFLICT, "规则名已存在：" + name);
        }
        rebuildCache();
    }

    public void delete(Long id) {
        requireRule(id);
        if (!rateLimitRuleRepository.deleteById(id)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "限流规则不存在或已被删除");
        }
        rebuildCache();
    }

    /**
     * 启用/停用。停用规则会从 Redis 中移除（网关回退到剩余启用规则或 yml 静态规则），
     * 而不是在网关侧再维护一个停用标记，避免两处状态不一致。
     */
    public void changeEnabled(Long id, boolean enabled) {
        requireRule(id);
        rateLimitRuleRepository.updateEnabled(id, enabled);
        rebuildCache();
    }

    private RateLimitRule buildRule(Long id, String name, RateLimitRuleCommand command, boolean fallbackEnabled) {
        List<String> paths = normalizePaths(command);
        String dimension = normalizeDimension(command.dimension());
        int limit = requirePositive(command.limit(), "窗口内允许请求数必须大于 0");
        long windowSeconds = requirePositive(command.windowSeconds(), "窗口长度必须大于 0");
        if (windowSeconds > Integer.MAX_VALUE) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "窗口长度不能超过 2147483647 秒");
        }
        int priority = command.priority() == null ? DEFAULT_PRIORITY : command.priority();
        if (priority < 0) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "优先级不能小于 0");
        }
        boolean enabled = command.enabled() == null ? fallbackEnabled : command.enabled();
        return new RateLimitRule(id, name, paths, dimension, limit, windowSeconds, priority, enabled);
    }

    private String normalizeName(RateLimitRuleCommand command) {
        if (command == null || !StringUtils.hasText(command.name())) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "规则名不能为空");
        }
        String name = command.name().trim();
        if (name.length() > MAX_NAME_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "规则名不能超过 " + MAX_NAME_LENGTH + " 个字符");
        }
        return name;
    }

    /**
     * 路径规范化：去空白、去重、校验前缀与总长度。
     * 网关用 AntPathMatcher 匹配请求的绝对路径，不以 / 开头的规则永远匹配不到，属于无效配置，提前拒绝。
     */
    private List<String> normalizePaths(RateLimitRuleCommand command) {
        if (command.paths() == null || command.paths().isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "Ant 路径不能为空");
        }
        List<String> paths = new ArrayList<>(command.paths().size());
        for (String rawPath : command.paths()) {
            if (!StringUtils.hasText(rawPath)) {
                continue;
            }
            String path = rawPath.trim();
            if (!path.startsWith("/")) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "Ant 路径必须以 / 开头：" + path);
            }
            if (!paths.contains(path)) {
                paths.add(path);
            }
        }
        if (paths.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "Ant 路径不能为空");
        }
        int totalLength = paths.stream().mapToInt(String::length).sum() + paths.size() - 1;
        if (totalLength > MAX_PATHS_TOTAL_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_INVALID,
                    "Ant 路径总长度不能超过 " + MAX_PATHS_TOTAL_LENGTH + " 个字符");
        }
        return paths;
    }

    private String normalizeDimension(String dimension) {
        if (!StringUtils.hasText(dimension)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "限流维度不能为空");
        }
        String normalized = dimension.trim().toUpperCase(Locale.ROOT);
        if (!RateLimitRule.SUPPORTED_DIMENSIONS.contains(normalized)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "限流维度只支持 USER / IP / AUTO");
        }
        return normalized;
    }

    private int requirePositive(Integer value, String message) {
        if (value == null || value <= 0) {
            throw new BusinessException(ResultCode.PARAM_INVALID, message);
        }
        return value;
    }

    private long requirePositive(Long value, String message) {
        if (value == null || value <= 0) {
            throw new BusinessException(ResultCode.PARAM_INVALID, message);
        }
        return value;
    }

    private RateLimitRule requireRule(Long id) {
        if (id == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则 ID 不能为空");
        }
        return rateLimitRuleRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "限流规则不存在"));
    }

    private void rebuildCache() {
        try {
            rateLimitRuleRedisPublisher.rebuildAll();
        } catch (RuntimeException e) {
            // 兜底：Publisher 内部已捕获 Redis 异常，这里再包一层防止任何意外异常影响已成功的数据库写入
            log.error("规则写库成功但同步 Redis 失败，等待下次变更或服务重启重建", e);
        }
    }
}
