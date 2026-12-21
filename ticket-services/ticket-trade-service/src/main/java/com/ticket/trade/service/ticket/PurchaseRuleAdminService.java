package com.ticket.trade.service.ticket;

import com.ticket.trade.entity.ticket.PurchaseRule;

import java.util.List;

public interface PurchaseRuleAdminService {

    List<PurchaseRule> listOverrides();

    void save(Long programId, PurchaseRule rule);

    void delete(Long programId);
}
