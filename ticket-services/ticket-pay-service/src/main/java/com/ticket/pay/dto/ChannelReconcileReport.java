package com.ticket.pay.dto;

import com.ticket.pay.entity.ChannelReconcileBatch;
import com.ticket.pay.entity.ChannelReconcileFinding;

import java.util.List;

public record ChannelReconcileReport(
        ChannelReconcileBatch batch,
        List<ChannelReconcileFinding> findings
) {
}
