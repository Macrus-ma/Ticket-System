package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.ticket.domain.model.QuotaHolder;
import com.ticket.ticket.domain.repository.QuotaRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.QuotaAccountMapper;
import com.ticket.ticket.infrastructure.persistence.mapper.QuotaHolderMapper;
import com.ticket.ticket.infrastructure.persistence.mapper.QuotaIdentityMapper;
import com.ticket.ticket.infrastructure.persistence.po.QuotaHolderPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public class QuotaRepositoryImpl implements QuotaRepository {

    private final QuotaHolderMapper holders;
    private final QuotaAccountMapper accounts;
    private final QuotaIdentityMapper identities;

    public QuotaRepositoryImpl(QuotaHolderMapper holders, QuotaAccountMapper accounts,
                               QuotaIdentityMapper identities) {
        this.holders = holders;
        this.accounts = accounts;
        this.identities = identities;
    }

    @Override
    public List<QuotaHolder> findByOrderNumber(String orderNumber) {
        return holders.selectList(Wrappers.<QuotaHolderPO>lambdaQuery().
                        eq(QuotaHolderPO::getOrderNumber, orderNumber).
                        orderByAsc(QuotaHolderPO::getId)).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public void insertHolder(QuotaHolder holder) {
        QuotaHolderPO po = new QuotaHolderPO();
        po.setId(holder.id());
        po.setOrderNumber(holder.orderNumber());
        po.setTicketUserId(holder.ticketUserId());
        po.setUserId(holder.userId());
        po.setProgramId(holder.programId());
        po.setShowTimeId(holder.showTimeId());
        po.setHolderName(holder.holderName());
        po.setIdType(holder.idType());
        po.setIdLast4(holder.idLast4());
        po.setIdHash(holder.idHash());
        po.setState(holder.state());
        po.setExpireAt(holder.expireAt());
        po.setVersion(0);
        holders.insert(po);
    }

    @Override
    public boolean increaseAccountUsage(Long showTimeId, Long userId, int quantity, int limit) {
        accounts.ensureRow(showTimeId, userId);
        return accounts.increase(showTimeId, userId, quantity, limit) > 0;
    }

    @Override
    public void decreaseAccountUsage(Long showTimeId, Long userId, int quantity) {
        accounts.decrease(showTimeId, userId, quantity);
    }

    @Override
    public boolean increaseIdentityUsage(Long showTimeId, String idHash, int quantity, int limit) {
        identities.ensureRow(showTimeId, idHash);
        return identities.increase(showTimeId, idHash, quantity, limit) > 0;
    }

    @Override
    public void decreaseIdentityUsage(Long showTimeId, String idHash, int quantity) {
        identities.decrease(showTimeId, idHash, quantity);
    }

    @Override
    public boolean transitionState(Long holderId, int fromState, int toState) {
        return holders.transitionState(holderId, fromState, toState) > 0;
    }

    @Override
    public void forceConfirmed(Long holderId) {
        holders.forceConfirmed(holderId);
    }

    @Override
    public int countDistinctUsersByIdHashSince(String idHash, Long currentUserId, LocalDateTime since) {
        return holders.countDistinctUsersByIdHashSince(idHash, currentUserId, since);
    }

    @Override
    public List<String> findExpiredHeldOrderNumbers(LocalDateTime now, int limit) {
        return holders.findExpiredHeldOrderNumbers(now, Math.max(1, limit));
    }

    @Override
    public int accountUsage(Long showTimeId, Long userId) {
        return accounts.findUsedCount(showTimeId, userId);
    }

    @Override
    public int identityUsage(Long showTimeId, String idHash) {
        return identities.findUsedCount(showTimeId, idHash);
    }

    @Override
    public boolean migrateHolderShowTime(Long holderId, Long fromShowTimeId, Long toShowTimeId) {
        return holders.migrateShowTime(holderId, fromShowTimeId, toShowTimeId) > 0;
    }

    private QuotaHolder toDomain(QuotaHolderPO po) {
        return new QuotaHolder(po.getId(), po.getOrderNumber(), po.getTicketUserId(), po.getUserId(),
                po.getProgramId(), po.getShowTimeId(), po.getHolderName(), po.getIdType(), po.getIdLast4(),
                po.getIdHash(), po.getState(), po.getExpireAt());
    }
}
