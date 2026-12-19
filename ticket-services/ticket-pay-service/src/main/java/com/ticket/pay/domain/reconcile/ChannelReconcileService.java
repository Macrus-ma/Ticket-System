package com.ticket.pay.domain.reconcile;

import java.util.List;
import java.util.Optional;

public interface ChannelReconcileService {

    ChannelReconcileReport reconcile(ChannelReconcileCommand command);

    Optional<ChannelReconcileReport> findReport(String batchNo);

    List<ChannelReconcileBatch> recentBatches(int limit);
}
