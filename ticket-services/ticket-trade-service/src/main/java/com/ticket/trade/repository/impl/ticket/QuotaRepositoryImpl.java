package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.trade.entity.ticket.QuotaHolder;
import com.ticket.trade.mapper.ticket.QuotaAccountMapper;
import com.ticket.trade.mapper.ticket.QuotaHolderMapper;
import com.ticket.trade.mapper.ticket.QuotaIdentityMapper;
import com.ticket.trade.repository.ticket.QuotaRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

@Repository
@RequiredArgsConstructor
public class QuotaRepositoryImpl extends ServiceImpl<QuotaHolderMapper, QuotaHolder> implements QuotaRepository {

    private static final int MAX_CACHED_ROWS = 50_000;

    private final QuotaAccountMapper quotaAccountMapper;
    private final QuotaIdentityMapper quotaIdentityMapper;
    // 额度计数行一旦创建不会删除；只缓存已成功提交的行，事务回滚不会污染缓存。
    private final ConcurrentHashMap<AccountRowKey, Boolean> existingAccountRows = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<IdentityRowKey, Boolean> existingIdentityRows = new ConcurrentHashMap<>();

    @Override
    public List<QuotaHolder> findByOrderNumber(String orderNumber) {
        return baseMapper.selectList(Wrappers.<QuotaHolder>lambdaQuery().
                eq(QuotaHolder::getOrderNumber, orderNumber).
                orderByAsc(QuotaHolder::getId));
    }

    @Override
    public boolean increaseAccountUsage(Long showTimeId, Long userId, int quantity, int limit) {
        AccountRowKey key = new AccountRowKey(showTimeId, userId);
        if (!existingAccountRows.containsKey(key)) {
            quotaAccountMapper.ensureRow(showTimeId, userId);
            rememberAfterCommit(existingAccountRows, key);
        }
        return quotaAccountMapper.increase(showTimeId, userId, quantity, limit) > 0;
    }

    @Override
    public void decreaseAccountUsage(Long showTimeId, Long userId, int quantity) {
        quotaAccountMapper.decrease(showTimeId, userId, quantity);
    }

    @Override
    public boolean increaseIdentityUsage(Long showTimeId, String idHash, int quantity, int limit) {
        IdentityRowKey key = new IdentityRowKey(showTimeId, idHash);
        if (!existingIdentityRows.containsKey(key)) {
            quotaIdentityMapper.ensureRow(showTimeId, idHash);
            rememberAfterCommit(existingIdentityRows, key);
        }
        return quotaIdentityMapper.increase(showTimeId, idHash, quantity, limit) > 0;
    }

    @Override
    public void decreaseIdentityUsage(Long showTimeId, String idHash, int quantity) {
        quotaIdentityMapper.decrease(showTimeId, idHash, quantity);
    }

    @Override
    public boolean transitionState(Long holderId, int fromState, int toState) {
        return baseMapper.transitionState(holderId, fromState, toState) > 0;
    }

    @Override
    public void forceConfirmed(Long holderId) {
        baseMapper.forceConfirmed(holderId);
    }

    @Override
    public int countDistinctUsersByIdHashSince(String idHash, Long currentUserId, LocalDateTime since) {
        return baseMapper.countDistinctUsersByIdHashSince(idHash, currentUserId, since);
    }

    @Override
    public List<String> findExpiredHeldOrderNumbers(LocalDateTime now, int limit) {
        return baseMapper.findExpiredHeldOrderNumbers(now, Math.max(1, limit));
    }

    @Override
    public int accountUsage(Long showTimeId, Long userId) {
        return quotaAccountMapper.findUsedCount(showTimeId, userId);
    }

    @Override
    public int identityUsage(Long showTimeId, String idHash) {
        return quotaIdentityMapper.findUsedCount(showTimeId, idHash);
    }

    @Override
    public boolean migrateHolderShowTime(Long holderId, Long fromShowTimeId, Long toShowTimeId) {
        return baseMapper.migrateShowTime(holderId, fromShowTimeId, toShowTimeId) > 0;
    }

    private <K> void rememberAfterCommit(ConcurrentHashMap<K, Boolean> cache, K key) {
        Runnable remember = () -> {
            if (cache.size() < MAX_CACHED_ROWS || cache.containsKey(key)) {
                cache.put(key, Boolean.TRUE);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    remember.run();
                }
            });
        } else {
            remember.run();
        }
    }

    private record AccountRowKey(Long showTimeId, Long userId) {
    }

    private record IdentityRowKey(Long showTimeId, String idHash) {
    }
}
