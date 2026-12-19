package com.ticket.pay.interfaces.dto;

import java.util.List;

public record ChannelReconcileReportResponse(
        ChannelReconcileBatchResponse batch,
        List<ChannelReconcileFindingResponse> findings
) {
}
