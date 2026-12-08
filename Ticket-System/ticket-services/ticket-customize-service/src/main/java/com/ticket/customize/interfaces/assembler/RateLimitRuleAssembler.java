package com.ticket.customize.interfaces.assembler;

import com.ticket.customize.application.command.RateLimitRuleCommand;
import com.ticket.customize.domain.model.RateLimitRule;
import com.ticket.customize.interfaces.dto.RateLimitRuleResponse;
import com.ticket.customize.interfaces.dto.RateLimitRuleSaveRequest;
import org.springframework.stereotype.Component;

/**
 * 接口层 DTO ↔ 应用层命令/领域模型的转换。集中在一处，避免 Controller 里散落字段映射。
 */
@Component
public class RateLimitRuleAssembler {

    public RateLimitRuleCommand toCommand(RateLimitRuleSaveRequest request) {
        // 接口层沿用 0/1 表示启停（与列表返回、数据库一致），应用层用 Boolean 表达语义更清楚
        Integer enabled = request.enabled();
        return new RateLimitRuleCommand(
                request.name(),
                request.paths(),
                request.dimension(),
                request.limit(),
                request.windowSeconds(),
                request.priority(),
                enabled == null ? null : enabled == 1);
    }

    public RateLimitRuleResponse toResponse(RateLimitRule rule) {
        return new RateLimitRuleResponse(
                rule.id(),
                rule.name(),
                rule.paths(),
                rule.dimension(),
                rule.limit(),
                rule.windowSeconds(),
                rule.priority(),
                rule.enabled() ? 1 : 0);
    }
}
