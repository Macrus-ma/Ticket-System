package com.ticket.basedata.application;

import com.ticket.basedata.application.command.ChannelSaveCommand;
import com.ticket.basedata.domain.model.Channel;
import com.ticket.basedata.domain.repository.ChannelCacheRepository;
import com.ticket.basedata.domain.repository.ChannelRepository;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.exception.NotFoundException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 渠道用例编排：管理端 CRUD + 内部只读查询 + 验签缓存维护。
 * <p>
 * 缓存维护策略：先写库、再同步 Redis（Cache-Aside 的写路径）。渠道启用状态属于安全配置，
 * 缓存写失败会让本方法直接抛异常，从而让数据库事务回滚，避免“库里已禁用、网关仍放行”。
 * 启动预热由 {@code ChannelCacheWarmupRunner} 调用 {@link #refreshChannelCache()} 完成。
 * </p>
 */
@Service
public class ChannelApplicationService {

    private static final Logger log = LoggerFactory.getLogger(ChannelApplicationService.class);

    /** d_channel.status：1 启用、0 禁用 */
    private static final int STATUS_ENABLED = 1;
    private static final int STATUS_DISABLED = 0;

    /** 渠道编码要拼进 Redis field 与请求头，限制为字母/数字/下划线/中划线，长度对齐 d_channel.code VARCHAR(20) */
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,20}$");
    private static final int MAX_NAME_LENGTH = 50;

    private final ChannelRepository channelRepository;
    private final ChannelCacheRepository channelCacheRepository;

    public ChannelApplicationService(ChannelRepository channelRepository,
                                     ChannelCacheRepository channelCacheRepository) {
        this.channelRepository = channelRepository;
        this.channelCacheRepository = channelCacheRepository;
    }

    /** 管理端列表（含禁用渠道，供运营查看与切换状态） */
    public List<Channel> listAll() {
        return channelRepository.listAll();
    }

    /**
     * 内部只读查询：只返回网关/其他服务需要的字段，调用方装配时不得带出 tokenSecret。
     */
    public Channel getByCode(String code) {
        String normalized = code == null ? null : code.trim();
        if (!StringUtils.hasText(normalized)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "渠道编码不能为空");
        }
        return channelRepository.findByCode(normalized)
                .orElseThrow(() -> new NotFoundException("渠道不存在"));
    }

    @Transactional(rollbackFor = Exception.class)
    public Long create(ChannelSaveCommand command) {
        Channel channel = validateAndBuild(null, command);
        if (channelRepository.existsByCode(channel.code())) {
            throw new BusinessException(ResultCode.CONFLICT, "渠道编码已存在");
        }
        try {
            channelRepository.insert(channel);
        } catch (DuplicateKeyException e) {
            // 并发新增同一编码时由 uk_code 兜底，翻译成可展示的中文提示
            throw new BusinessException(ResultCode.CONFLICT, "渠道编码已存在");
        }
        syncCache(channel, null);
        log.info("渠道新增成功 channelId={} code={} status={}", channel.id(), channel.code(), channel.status());
        return channel.id();
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(Long id, ChannelSaveCommand command) {
        Channel existing = channelRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("渠道不存在"));
        Channel updated = validateAndBuild(id, command);
        // 编码可改，但必须保持全局唯一；改了编码要同时清理旧 field，否则网关还能用旧编码验签
        if (!existing.code().equals(updated.code()) && channelRepository.existsByCode(updated.code())) {
            throw new BusinessException(ResultCode.CONFLICT, "渠道编码已存在");
        }
        try {
            channelRepository.update(updated);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.CONFLICT, "渠道编码已存在");
        }
        syncCache(updated, existing.code());
        log.info("渠道更新成功 channelId={} code={} status={}", id, updated.code(), updated.status());
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        Channel existing = channelRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("渠道不存在"));
        channelRepository.deleteById(id);
        channelCacheRepository.remove(existing.code());
        log.info("渠道删除成功 channelId={} code={}", id, existing.code());
    }

    /**
     * 全量刷新验签缓存：启动预热与缓存修复共用。
     * 只写启用渠道，保证网关侧“缓存里存在 == 渠道可用”。
     */
    public void refreshChannelCache() {
        List<Channel> enabledChannels = channelRepository.listEnabled();
        channelCacheRepository.syncEnabled(enabledChannels);
        log.info("渠道验签缓存预热完成，启用渠道数={}", enabledChannels.size());
    }

    /** 单个渠道写缓存：启用则写入，禁用则移除；编码变更时额外清理旧 field */
    private void syncCache(Channel channel, String previousCode) {
        if (previousCode != null && !previousCode.equals(channel.code())) {
            channelCacheRepository.remove(previousCode);
        }
        if (channel.isEnabled()) {
            channelCacheRepository.put(channel);
        } else {
            channelCacheRepository.remove(channel.code());
        }
    }

    private Channel validateAndBuild(Long id, ChannelSaveCommand command) {
        if (command == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "渠道信息不能为空");
        }
        String code = command.code() == null ? null : command.code().trim();
        if (!StringUtils.hasText(code)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "渠道编码不能为空");
        }
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new BusinessException(ResultCode.PARAM_INVALID,
                    "渠道编码只能包含字母、数字、下划线和中划线，长度不超过 20 位");
        }
        String name = command.name() == null ? null : command.name().trim();
        if (!StringUtils.hasText(name)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "渠道名称不能为空");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "渠道名称最多 50 个字符");
        }
        int status = command.status() == null ? STATUS_ENABLED : command.status();
        if (status != STATUS_ENABLED && status != STATUS_DISABLED) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "渠道状态只支持 1 启用 / 0 禁用");
        }
        String signPublicKey = trimToNull(command.signPublicKey());
        if (signPublicKey != null
                && (!signPublicKey.contains("BEGIN PUBLIC KEY") || !signPublicKey.contains("END PUBLIC KEY"))) {
            // 网关按 PEM 解析公钥，格式不对会在线上表现为 403，这里提前拦住并给出可操作提示
            throw new BusinessException(ResultCode.PARAM_INVALID,
                    "验签公钥需为 PEM 格式（形如 -----BEGIN PUBLIC KEY----- ... -----END PUBLIC KEY-----）");
        }
        String tokenSecret = command.tokenSecret() == null ? "" : command.tokenSecret().trim();
        if (tokenSecret.length() > 255) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "渠道密钥最多 255 个字符");
        }
        Long channelId = id == null ? SnowflakeIdGenerator.getInstance().nextId() : id;
        return new Channel(channelId, code, name, signPublicKey, tokenSecret, status);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
