package com.ticket.pay.service;

import com.ticket.pay.dto.ChannelReconcileCommand;
import com.ticket.pay.dto.ChannelReconcileReport;
import com.ticket.pay.entity.ChannelReconcileBatch;

import java.util.List;
import java.util.Optional;

public interface ChannelReconcileService {

    ChannelReconcileReport reconcile(ChannelReconcileCommand command);

    Optional<ChannelReconcileReport> findReport(String batchNo);

    List<ChannelReconcileBatch> recentBatches(int limit);
}
