package com.ticket.order.application;

import com.ticket.order.application.reconcile.ReconcileCommand;
import com.ticket.order.application.reconcile.ReconcileReport;
import com.ticket.order.domain.model.ReconcileRecord;

import java.util.List;

public interface ReconcileService {

    ReconcileReport reconcile(ReconcileCommand command);

    List<ReconcileRecord> listRecentRecords(int limit);
}
