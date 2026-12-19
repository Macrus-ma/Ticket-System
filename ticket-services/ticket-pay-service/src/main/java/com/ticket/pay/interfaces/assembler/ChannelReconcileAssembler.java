package com.ticket.pay.interfaces.assembler;

import com.ticket.pay.domain.reconcile.ChannelReconcileBatch;
import com.ticket.pay.domain.reconcile.ChannelReconcileFinding;
import com.ticket.pay.domain.reconcile.ChannelReconcileReport;
import com.ticket.pay.interfaces.dto.ChannelReconcileBatchResponse;
import com.ticket.pay.interfaces.dto.ChannelReconcileFindingResponse;
import com.ticket.pay.interfaces.dto.ChannelReconcileReportResponse;

import java.util.List;

public final class ChannelReconcileAssembler {

    private ChannelReconcileAssembler() {
    }

    public static ChannelReconcileReportResponse toResponse(ChannelReconcileReport report) {
        return new ChannelReconcileReportResponse(toBatchResponse(report.batch()),
                report.findings().stream().map(ChannelReconcileAssembler::toFindingResponse).toList());
    }

    public static ChannelReconcileBatchResponse toBatchResponse(ChannelReconcileBatch batch) {
        return new ChannelReconcileBatchResponse(
                batch.getId(),
                batch.getBatchNo(),
                batch.getChannel(),
                batch.getSource() == null ? null : batch.getSource().name(),
                batch.getWindowStart(),
                batch.getWindowEnd(),
                batch.getStatus() == null ? null : batch.getStatus().name(),
                batch.getScannedPaymentCount(),
                batch.getScannedRefundCount(),
                batch.getChannelBillCount(),
                batch.getFindingCount(),
                batch.getTriggerType(),
                batch.getOperatorId(),
                batch.getErrorMessage(),
                batch.getStartedAt(),
                batch.getFinishedAt());
    }

    public static List<ChannelReconcileBatchResponse> toBatchResponses(List<ChannelReconcileBatch> batches) {
        return batches.stream().map(ChannelReconcileAssembler::toBatchResponse).toList();
    }

    private static ChannelReconcileFindingResponse toFindingResponse(ChannelReconcileFinding finding) {
        return new ChannelReconcileFindingResponse(
                finding.getId(),
                finding.getBizType(),
                finding.getBizNo(),
                finding.getOrderNumber(),
                finding.getChannel(),
                finding.getChannelTradeNo(),
                finding.getFindingType() == null ? null : finding.getFindingType().name(),
                finding.getFindingType() == null ? null : finding.getFindingType().label(),
                finding.getSeverity() == null ? null : finding.getSeverity().name(),
                finding.getLocalStatus(),
                finding.getChannelStatus(),
                finding.getLocalAmount(),
                finding.getChannelAmount(),
                finding.getDetail(),
                finding.getCheckedAt());
    }
}
