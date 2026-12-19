package com.ticket.ticket.infrastructure.persistence.po;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class PurchaseRulePO {

    private Long programId;

    private Integer maxPerAccount;

    private Integer maxPerId;

    private Integer verifyEarlyMinutes;

    private Integer verifyLateMinutes;
}
