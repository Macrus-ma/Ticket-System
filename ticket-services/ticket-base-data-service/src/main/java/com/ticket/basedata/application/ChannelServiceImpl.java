package com.ticket.basedata.application;

import com.ticket.basedata.application.command.ChannelSaveCommand;
import com.ticket.basedata.domain.model.Channel;
import com.ticket.basedata.domain.repository.ChannelCacheRepository;
import com.ticket.basedata.domain.repository.ChannelRepository;
import com.ticket.basedata.application.ChannelService;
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
import java.util.Objects;

/**
 * 渠道用例编排：管理端 CRUD + 内部只读查询 + 验签缓存维护。
 * <p>
 * 缓存维护策略：先写库、再同步 Redis（Cache-Aside 的写路径）。渠道启用状态属于安全配置，
 * 缓存写失败会让本方法直接抛异常，从而让数据库事务回滚，避免“库里已禁用、网关仍放行”。
 * 启动预热由 {@code ChannelCacheWarmupRunner} 调用 {@link #refreshChannelCache()} 完成。
 * </p>
 */
@Service
public class ChannelServiceImpl implements ChannelService {

    private static final Logger log = LoggerFactory.getLogger(ChannelServiceImpl.class);

    /** d_channel.status：1 启用、0 禁用 */
    private static final int STATUS_ENABLED = 1;

    private final ChannelRepository channelRepository;
    private final ChannelCacheRepository channelCacheRepository;

    public ChannelServiceImpl(ChannelRepository channelRepository,
                                     ChannelCacheRepository channelCacheRepository) {
        this.channelRepository = channelRepository;
        this.channelCacheRepository = channelCacheRepository;
    }

    /** 管理端列表（含禁用渠道，供运营查看与切换状态） */
    @Override
    public List<Channel> listAll() {
        return channelRepository.listAll();
    }

    /**
     * 内部只读查询：只返回网关/其他服务需要的字段，调用方装配时不得带出 tokenSecret。
     */
    @Override
    public Channel getByCode(String code) {
        if (!StringUtils.hasText(code)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "渠道编码不能为空");
        }
        return channelRepository.findByCode(code.trim()).
                orElseThrow(() -> new NotFoundException("渠道不存在"));
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public Long create(ChannelSaveCommand command) {
        Channel channel = buildChannel(SnowflakeIdGenerator.getInstance().nextId(), command);
        saveChannel(() -> channelRepository.insert(channel));
        syncCache(channel, null);
        log.info("渠道新增成功 channelId={} code={} status={}", channel.id(), channel.code(), channel.status());
        return channel.id();
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public void update(Long id, ChannelSaveCommand command) {
        Channel existing = channelRepository.findById(id).
                orElseThrow(() -> new NotFoundException("渠道不存在"));
        Channel updated = buildChannel(id, command);
        saveChannel(() -> channelRepository.update(updated));
        syncCache(updated, existing.code());
        log.info("渠道更新成功 channelId={} code={} status={}", id, updated.code(), updated.status());
    }

    private void saveChannel(Runnable save) {
        try {
            save.run();
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.CONFLICT, "渠道编码已存在");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public void delete(Long id) {
        Channel existing = channelRepository.findById(id).
                orElseThrow(() -> new NotFoundException("渠道不存在"));
        channelRepository.deleteById(id);
        channelCacheRepository.remove(existing.code());
        log.info("渠道删除成功 channelId={} code={}", id, existing.code());
    }

    /**
     * 全量刷新验签缓存：启动预热与缓存修复共用。
     * 只写启用渠道，保证网关侧“缓存里存在 == 渠道可用”。
     */
    @Override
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

    /**
     * 组装领域模型。trim/空白归一化已在请求边界（ChannelSaveRequest 紧凑构造器）完成，
     * 这里只补默认值与 PEM 格式这类业务校验。
     */
    private Channel buildChannel(Long id, ChannelSaveCommand command) {
        if (command.signPublicKey() != null
                && (!command.signPublicKey().contains("BEGIN PUBLIC KEY")
                || !command.signPublicKey().contains("END PUBLIC KEY"))) {
            // 网关按 PEM 解析公钥，格式不对会在线上表现为 403，这里提前拦住并给出可操作提示
            throw new BusinessException(ResultCode.PARAM_INVALID,
                    "验签公钥需为 PEM 格式（形如 -----BEGIN PUBLIC KEY----- ... -----END PUBLIC KEY-----）");
        }
        int status = Objects.requireNonNullElse(command.status(), STATUS_ENABLED);
        return new Channel(id, command.code(), command.name(), command.signPublicKey(),
                command.tokenSecret(), status);
    }
}
