package com.ticket.pay.vo;

import java.util.List;

public record ChannelReconcileReportResponse(
        ChannelReconcileBatchResponse batch,
        List<ChannelReconcileFindingResponse> findings
) {
}
