package com.ticket.pay.domain.repository;

import com.ticket.pay.domain.reconcile.ChannelReconcileBatch;
import com.ticket.pay.domain.reconcile.ChannelReconcileFinding;

import java.util.List;
import java.util.Optional;

public interface ChannelReconcileRepository {

    void saveBatch(ChannelReconcileBatch batch);

    void updateBatch(ChannelReconcileBatch batch);

    void insertFindings(List<ChannelReconcileFinding> findings);

    Optional<ChannelReconcileBatch> findBatchByNo(String batchNo);

    List<ChannelReconcileBatch> findRecentBatches(int limit);

    List<ChannelReconcileFinding> findFindings(String batchNo, int limit);
}
