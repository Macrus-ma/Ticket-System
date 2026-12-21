package com.ticket.trade.service.order;

import com.ticket.trade.dto.reconcile.order.ReconcileCommand;
import com.ticket.trade.dto.reconcile.order.ReconcileReport;
import com.ticket.trade.entity.order.ReconcileRecord;

import java.util.List;

public interface ReconcileService {

    ReconcileReport reconcile(ReconcileCommand command);

    List<ReconcileRecord> listRecentRecords(int limit);
}
