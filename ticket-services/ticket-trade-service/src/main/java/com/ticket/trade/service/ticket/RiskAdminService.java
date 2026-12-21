package com.ticket.trade.service.ticket;

import com.ticket.common.core.api.PageResult;
import com.ticket.trade.dto.ticket.RiskDecisionQuery;
import com.ticket.trade.entity.ticket.RiskBlacklist;
import com.ticket.trade.entity.ticket.RiskDecisionLog;
import com.ticket.trade.entity.ticket.RiskRule;

import java.time.LocalDateTime;
import java.util.List;

public interface RiskAdminService {

    List<RiskRule> listRules();

    RiskRule createRule(RiskRule draft);

    RiskRule updateRule(Long id, RiskRule draft);

    void setRuleEnabled(Long id, boolean enabled);

    void deleteRule(Long id);

    List<RiskBlacklist> listBlacklist();

    void addBlacklist(String subjectType, String rawSubjectValue, String reason, LocalDateTime expireAt);

    void deleteBlacklist(Long id);

    PageResult<RiskDecisionLog> pageDecisions(RiskDecisionQuery query, int page, int size);
}
