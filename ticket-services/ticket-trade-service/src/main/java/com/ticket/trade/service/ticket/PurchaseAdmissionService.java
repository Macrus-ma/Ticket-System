package com.ticket.trade.service.ticket;

import com.ticket.api.ticket.dto.PurchaseAdmissionCommand;
import com.ticket.api.ticket.dto.PurchaseAdmissionResult;

public interface PurchaseAdmissionService {

    PurchaseAdmissionResult admit(PurchaseAdmissionCommand command);

    void release(String orderNumber);
}
