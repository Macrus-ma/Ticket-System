package com.ticket.basedata.domain.repository;

import com.ticket.basedata.domain.model.Channel;

import java.util.List;

/**
 * 渠道验签缓存端口。领域层只描述“需要维护哪些缓存”，Redis 实现放在 infrastructure。
 * <p>
 * 该缓存是网关开放 API 验签的唯一数据源，属于安全配置：写失败不能静默吞掉，
 * 否则会出现“管理端显示已禁用、网关仍放行”的不一致，因此实现层让异常向上抛，
 * 由调用方（管理端写库事务）整体回滚或启动预热记录告警。
 * </p>
 */
public interface ChannelCacheRepository {

    /** 写入/覆盖单个启用渠道（field=code，value=渠道 JSON） */
    void put(Channel channel);

    /** 删除单个渠道缓存（禁用或删除渠道时调用） */
    void remove(String code);

    /** 全量重建：只保留启用渠道，用于启动预热与数据修复，避免历史脏 field 残留 */
    void syncEnabled(List<Channel> channels);
}
