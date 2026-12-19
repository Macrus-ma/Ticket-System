package com.ticket.pay.domain.reconcile;

import java.util.List;

public record ChannelReconcileReport(
        ChannelReconcileBatch batch,
        List<ChannelReconcileFinding> findings
) {
}
