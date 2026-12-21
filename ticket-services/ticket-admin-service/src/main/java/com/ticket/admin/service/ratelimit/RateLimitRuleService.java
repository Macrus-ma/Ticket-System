package com.ticket.admin.service.ratelimit;

import com.ticket.admin.dto.command.ratelimit.RateLimitRuleCommand;
import com.ticket.admin.entity.ratelimit.RateLimitRule;

import java.util.List;

public interface RateLimitRuleService {

    List<RateLimitRule> listRules();

    Long create(RateLimitRuleCommand command);

    void update(Long id, RateLimitRuleCommand command);

    void delete(Long id);

    void changeEnabled(Long id, boolean enabled);
}
