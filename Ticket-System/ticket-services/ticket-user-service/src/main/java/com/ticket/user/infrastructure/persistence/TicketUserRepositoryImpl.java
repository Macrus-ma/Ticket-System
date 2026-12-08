package com.ticket.user.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.user.domain.model.TicketUser;
import com.ticket.user.domain.repository.TicketUserRepository;
import com.ticket.user.infrastructure.persistence.mapper.TicketUserMapper;
import com.ticket.user.infrastructure.persistence.po.TicketUserPO;
import com.ticket.user.infrastructure.security.AesGcmCipher;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 购票人仓储实现：写入时加密证件号并保存脱敏值，读取时解密（只给内部接口和下单快照使用）。
 */
@Repository
public class TicketUserRepositoryImpl implements TicketUserRepository {

    private final TicketUserMapper ticketUserMapper;
    private final AesGcmCipher cipher;

    public TicketUserRepositoryImpl(TicketUserMapper ticketUserMapper, AesGcmCipher cipher) {
        this.ticketUserMapper = ticketUserMapper;
        this.cipher = cipher;
    }

    @Override
    public Optional<TicketUser> findById(Long id) {
        return Optional.ofNullable(ticketUserMapper.selectById(id)).map(this::toDomain);
    }

    @Override
    public List<TicketUser> listByUserId(Long userId) {
        LambdaQueryWrapper<TicketUserPO> wrapper = new LambdaQueryWrapper<TicketUserPO>()
                .eq(TicketUserPO::getUserId, userId)
                .orderByDesc(TicketUserPO::getCreateTime)
                .orderByDesc(TicketUserPO::getId);
        return ticketUserMapper.selectList(wrapper).stream().map(this::toDomain).toList();
    }

    @Override
    public int countByUserId(Long userId) {
        Long count = ticketUserMapper.selectCount(new LambdaQueryWrapper<TicketUserPO>()
                .eq(TicketUserPO::getUserId, userId));
        return count == null ? 0 : count.intValue();
    }

    @Override
    public void save(TicketUser ticketUser) {
        TicketUserPO po = new TicketUserPO();
        po.setId(ticketUser.id());
        po.setUserId(ticketUser.userId());
        po.setName(ticketUser.name());
        po.setIdType(ticketUser.idType());
        po.setIdNumber(cipher.encrypt(ticketUser.idNumber()));
        po.setIdMasked(ticketUser.idMasked());
        po.setMobile(ticketUser.mobile());
        ticketUserMapper.insert(po);
    }

    @Override
    public int deleteByIdAndUserId(Long id, Long userId) {
        return ticketUserMapper.delete(new LambdaQueryWrapper<TicketUserPO>()
                .eq(TicketUserPO::getId, id)
                .eq(TicketUserPO::getUserId, userId));
    }

    private TicketUser toDomain(TicketUserPO po) {
        return new TicketUser(
                po.getId(),
                po.getUserId(),
                po.getName(),
                po.getIdType(),
                decrypt(po.getIdNumber()),
                po.getIdMasked(),
                po.getMobile());
    }

    private String decrypt(String encrypted) {
        if (encrypted == null || encrypted.isBlank()) {
            return "";
        }
        try {
            return cipher.decrypt(encrypted);
        } catch (IllegalStateException e) {
            // 解密失败通常是 DATA_KEY 与写入时不一致，必须给出可操作提示，不能把密文当成明文返回
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "证件号解密失败，请检查 ticket.security.data-key（DATA_KEY）是否与写入时一致");
        }
    }
}
