package com.ticket.trade.controller.ticket;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.trade.dto.ticket.RiskDecisionQuery;
import com.ticket.trade.entity.ticket.RiskBlacklist;
import com.ticket.trade.entity.ticket.RiskDecisionLog;
import com.ticket.trade.entity.ticket.RiskRule;
import com.ticket.trade.service.ticket.RiskAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 风控规则、黑名单与决策审计的管理端接口，仅 ADMIN 可调用。
 */
@Tag(name = "票务服务-管理端-风控", description = "风控规则、黑名单与决策审计")
@RestController
@RequestMapping("/ticket/admin/risk")
@RequiredArgsConstructor
public class RiskAdminController {

    private final RiskAdminService riskAdminService;

    @Operation(summary = "风控规则列表")
    @GetMapping("/rules")
    public Result<List<RuleView>> listRules() {
        UserContext.requireAdmin();
        return Result.ok(riskAdminService.listRules().stream().map(this::toView).toList());
    }

    @Operation(summary = "新增风控规则")
    @PostMapping("/rules")
    public Result<RuleView> createRule(@Valid
                                       @RequestBody RuleRequest request) {
        UserContext.requireAdmin();
        RiskRule saved = riskAdminService.createRule(toRule(null, request));
        return Result.ok(toView(saved));
    }

    @Operation(summary = "更新风控规则")
    @PutMapping("/rules/{id}")
    public Result<RuleView> updateRule(@PathVariable("id") Long id,
                                       @Valid
                                       @RequestBody RuleRequest request) {
        UserContext.requireAdmin();
        RiskRule updated = riskAdminService.updateRule(id, toRule(id, request));
        return Result.ok(toView(updated));
    }

    @Operation(summary = "启用或停用风控规则")
    @PutMapping("/rules/{id}/enabled")
    public Result<Void> setRuleEnabled(@PathVariable("id") Long id,
                                       @Valid
                                       @RequestBody EnabledRequest request) {
        UserContext.requireAdmin();
        riskAdminService.setRuleEnabled(id, request.enabled());
        return Result.ok();
    }

    @Operation(summary = "删除风控规则")
    @DeleteMapping("/rules/{id}")
    public Result<Void> deleteRule(@PathVariable("id") Long id) {
        UserContext.requireAdmin();
        riskAdminService.deleteRule(id);
        return Result.ok();
    }

    @Operation(summary = "黑名单列表")
    @GetMapping("/blacklist")
    public Result<List<BlacklistView>> listBlacklist() {
        UserContext.requireAdmin();
        return Result.ok(riskAdminService.listBlacklist().stream().map(this::toView).toList());
    }

    @Operation(summary = "加入黑名单", description = "USER/IP 填原值，DEVICE/ID 填原始标识由服务端哈希后存储；同对象重复加入会更新原因与过期时间")
    @PostMapping("/blacklist")
    public Result<Void> addBlacklist(@Valid
                                     @RequestBody BlacklistRequest request) {
        UserContext.requireAdmin();
        riskAdminService.addBlacklist(request.subjectType(), request.subjectValue(), request.reason(), request.expireAt());
        return Result.ok();
    }

    @Operation(summary = "移出黑名单")
    @DeleteMapping("/blacklist/{id}")
    public Result<Void> deleteBlacklist(@PathVariable("id") Long id) {
        UserContext.requireAdmin();
        riskAdminService.deleteBlacklist(id);
        return Result.ok();
    }

    @Operation(summary = "风控决策审计分页", description = "按时间倒序；size 最大 100")
    @GetMapping("/decisions")
    public Result<PageResult<DecisionView>> pageDecisions(
            @RequestParam(value = "userId", required = false) Long userId,
            @RequestParam(value = "orderNumber", required = false) String orderNumber,
            @RequestParam(value = "decision", required = false) String decision,
            @RequestParam(value = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(value = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        UserContext.requireAdmin();
        PageResult<RiskDecisionLog> result = riskAdminService.pageDecisions(
                new RiskDecisionQuery(userId, orderNumber, decision, from, to), page, size);
        return Result.ok(PageResult.of(result.records().stream().map(this::toView).toList(),
                result.total(), result.page(), result.size()));
    }

    private RiskRule toRule(Long id, RuleRequest request) {
        RiskRule rule = RiskRule.builder().
                ruleCode(request.ruleCode()).
                ruleName(request.ruleName()).
                ruleType(request.ruleType()).
                paramsJson(request.paramsJson()).
                action(request.action()).
                priority(request.priority()).
                enabled(request.enabled()).
                description(request.description()).
                build();
        rule.setId(id);
        return rule;
    }

    private RuleView toView(RiskRule rule) {
        return new RuleView(rule.getId(), rule.getRuleCode(), rule.getRuleName(), rule.getRuleType(),
                rule.getParamsJson(), rule.getAction(), rule.getPriority(), rule.getEnabled(),
                rule.getDescription());
    }

    private BlacklistView toView(RiskBlacklist item) {
        return new BlacklistView(item.getId(), item.getSubjectType(), item.getSubjectValue(), item.getReason(),
                item.getExpireAt(), item.getEnabled());
    }

    private DecisionView toView(RiskDecisionLog log) {
        return new DecisionView(log.getId(), log.getOrderNumber(), log.getUserId(), log.getDecision(),
                log.getRuleHits(), log.getClientIp(), log.getDeviceHash(), log.isCaptchaVerified(),
                log.getCreateTime());
    }

    public record RuleRequest(
            @NotBlank(message = "规则编码不能为空")
            @Size(max = 64, message = "规则编码不能超过 64 个字符")
            String ruleCode,
            @NotBlank(message = "规则名称不能为空")
            @Size(max = 100, message = "规则名称不能超过 100 个字符")
            String ruleName,
            @NotBlank(message = "规则类型不能为空") String ruleType,
            @NotBlank(message = "规则参数不能为空") String paramsJson,
            @NotBlank(message = "规则动作不能为空") String action,
            Integer priority,
            Boolean enabled,
            @Size(max = 255, message = "规则说明不能超过 255 个字符") String description) {
    }

    public record EnabledRequest(@NotNull(message = "启用状态不能为空") Boolean enabled) {
    }

    public record BlacklistRequest(
            @NotBlank(message = "黑名单类型不能为空") String subjectType,
            @NotBlank(message = "黑名单对象不能为空") String subjectValue,
            @Size(max = 255, message = "原因不能超过 255 个字符") String reason,
            LocalDateTime expireAt) {
    }

    public record RuleView(Long id, String ruleCode, String ruleName, String ruleType, String paramsJson,
                           String action, Integer priority, Boolean enabled, String description) {
    }

    public record BlacklistView(Long id, String subjectType, String subjectValue, String reason,
                                LocalDateTime expireAt, Boolean enabled) {
    }

    public record DecisionView(Long id, String orderNumber, Long userId, String decision, String ruleHits,
                               String clientIp, String deviceHash, boolean captchaVerified,
                               LocalDateTime createTime) {
    }
}
