package com.ticket.basedata.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.basedata.domain.model.Channel;
import com.ticket.basedata.domain.repository.ChannelRepository;
import com.ticket.basedata.infrastructure.persistence.converter.ChannelConverter;
import com.ticket.basedata.infrastructure.persistence.mapper.ChannelMapper;
import com.ticket.basedata.infrastructure.persistence.po.ChannelPO;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 渠道仓储实现：PO 与领域模型转换集中在这里。
 */
@Repository
public class ChannelRepositoryImpl implements ChannelRepository {

    /** d_channel.status：1 启用、0 禁用 */
    private static final int STATUS_ENABLED = 1;

    private final ChannelMapper channelMapper;
    private final ChannelConverter channelConverter;

    public ChannelRepositoryImpl(ChannelMapper channelMapper, ChannelConverter channelConverter) {
        this.channelMapper = channelMapper;
        this.channelConverter = channelConverter;
    }

    @Override
    public Optional<Channel> findById(Long id) {
        return Optional.ofNullable(channelMapper.selectById(id)).map(channelConverter::toDomain);
    }

    @Override
    public Optional<Channel> findByCode(String code) {
        LambdaQueryWrapper<ChannelPO> wrapper = new LambdaQueryWrapper<ChannelPO>()
                .eq(ChannelPO::getCode, code);
        return Optional.ofNullable(channelMapper.selectOne(wrapper)).map(channelConverter::toDomain);
    }

    @Override
    public List<Channel> listAll() {
        LambdaQueryWrapper<ChannelPO> wrapper = new LambdaQueryWrapper<ChannelPO>()
                .orderByAsc(ChannelPO::getCode);
        return channelMapper.selectList(wrapper).stream().map(channelConverter::toDomain).toList();
    }

    @Override
    public List<Channel> listEnabled() {
        LambdaQueryWrapper<ChannelPO> wrapper = new LambdaQueryWrapper<ChannelPO>()
                .eq(ChannelPO::getStatus, STATUS_ENABLED)
                .orderByAsc(ChannelPO::getCode);
        return channelMapper.selectList(wrapper).stream().map(channelConverter::toDomain).toList();
    }

    @Override
    public void insert(Channel channel) {
        channelMapper.insert(channelConverter.toPO(channel));
    }

    @Override
    public void update(Channel channel) {
        // 用实体更新而不是 UpdateWrapper，才能触发 BasePO 的 update_time 自动填充；
        // 代价是 null 字段不会写库，本表必填字段均由应用层保证非空，可接受。
        channelMapper.updateById(channelConverter.toPO(channel));
    }

    @Override
    public void deleteById(Long id) {
        // BasePO 带 @TableLogic，deleteById 实际是 deleted=1 的逻辑删除
        channelMapper.deleteById(id);
    }
}
