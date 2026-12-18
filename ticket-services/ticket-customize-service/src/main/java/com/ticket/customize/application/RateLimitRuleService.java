package com.ticket.customize.application;

import com.ticket.customize.application.command.RateLimitRuleCommand;
import com.ticket.customize.domain.model.RateLimitRule;

import java.util.List;

public interface RateLimitRuleService {

    List<RateLimitRule> listRules();

    Long create(RateLimitRuleCommand command);

    void update(Long id, RateLimitRuleCommand command);

    void delete(Long id);

    void changeEnabled(Long id, boolean enabled);
}
