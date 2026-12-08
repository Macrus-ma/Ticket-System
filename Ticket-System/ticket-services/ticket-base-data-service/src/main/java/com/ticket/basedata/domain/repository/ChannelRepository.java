package com.ticket.basedata.domain.repository;

import com.ticket.basedata.domain.model.Channel;

import java.util.List;
import java.util.Optional;

/**
 * 渠道仓储。接口在领域层，MyBatis 实现放在 infrastructure，领域层不感知持久化技术。
 */
public interface ChannelRepository {

    Optional<Channel> findById(Long id);

    Optional<Channel> findByCode(String code);

    /** 管理端列表：按 code 升序，便于运营按编码查找 */
    List<Channel> listAll();

    /** 启动预热与缓存刷新只加载启用渠道（status=1） */
    List<Channel> listEnabled();

    boolean existsByCode(String code);

    void insert(Channel channel);

    void update(Channel channel);

    /** 逻辑删除（deleted=1），与项目其他表的删除语义保持一致 */
    void deleteById(Long id);
}
