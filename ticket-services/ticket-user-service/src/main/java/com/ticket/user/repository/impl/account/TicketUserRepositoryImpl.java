package com.ticket.user.repository.impl.account;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.user.converter.account.TicketUserConverter;
import com.ticket.user.entity.account.TicketUser;
import com.ticket.user.entity.po.account.TicketUserPO;
import com.ticket.user.mapper.account.TicketUserMapper;
import com.ticket.user.repository.account.TicketUserRepository;
import com.ticket.user.security.account.AesGcmCipher;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 购票人仓储实现：写入时加密证件号并保存脱敏值，读取时解密（只给内部接口和下单快照使用）。
 */
@Repository
public class TicketUserRepositoryImpl implements TicketUserRepository {

    private final TicketUserMapper ticketUserMapper;
    private final TicketUserConverter ticketUserConverter;
    private final AesGcmCipher cipher;

    public TicketUserRepositoryImpl(TicketUserMapper ticketUserMapper, AesGcmCipher cipher,
                                    TicketUserConverter ticketUserConverter) {
        this.ticketUserMapper = ticketUserMapper;
        this.ticketUserConverter = ticketUserConverter;
        this.cipher = cipher;
    }

    @Override
    public Optional<TicketUser> findById(Long id) {
        return Optional.ofNullable(ticketUserMapper.selectById(id)).map(po -> ticketUserConverter.toDomain(po, cipher));
    }

    @Override
    public List<TicketUser> listByUserId(Long userId) {
        LambdaQueryWrapper<TicketUserPO> wrapper = new LambdaQueryWrapper<TicketUserPO>().
                eq(TicketUserPO::getUserId, userId).
                orderByDesc(TicketUserPO::getCreateTime).
                orderByDesc(TicketUserPO::getId);
        return ticketUserMapper.selectList(wrapper).stream().map(po -> ticketUserConverter.toDomain(po, cipher)).toList();
    }

    @Override
    public List<TicketUser> listByUserIdAndIds(Long userId, List<Long> ids) {
        LambdaQueryWrapper<TicketUserPO> wrapper = new LambdaQueryWrapper<TicketUserPO>().
                eq(TicketUserPO::getUserId, userId).
                in(TicketUserPO::getId, ids);
        return ticketUserMapper.selectList(wrapper).stream().
                map(po -> ticketUserConverter.toDomain(po, cipher)).
                toList();
    }

    @Override
    public int countByUserId(Long userId) {
        return ticketUserMapper.selectCount(new LambdaQueryWrapper<TicketUserPO>().
                eq(TicketUserPO::getUserId, userId)).intValue();
    }

    @Override
    public void save(TicketUser ticketUser) {
        ticketUserMapper.insert(ticketUserConverter.toPO(ticketUser, cipher));
    }

    @Override
    public int deleteByIdAndUserId(Long id, Long userId) {
        return ticketUserMapper.delete(new LambdaQueryWrapper<TicketUserPO>().
                eq(TicketUserPO::getId, id).
                eq(TicketUserPO::getUserId, userId));
    }
}
