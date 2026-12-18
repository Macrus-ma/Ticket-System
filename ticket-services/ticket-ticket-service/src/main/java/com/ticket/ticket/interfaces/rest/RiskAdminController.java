package com.ticket.ticket.interfaces.rest;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.ticket.application.RiskAdminService;
import com.ticket.ticket.domain.model.RiskBlacklist;
import com.ticket.ticket.domain.model.RiskDecisionLog;
import com.ticket.ticket.domain.model.RiskDecisionQuery;
import com.ticket.ticket.domain.model.RiskRule;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
public class RiskAdminController {

    private final RiskAdminService service;

    public RiskAdminController(RiskAdminService service) {
        this.service = service;
    }

    @Operation(summary = "风控规则列表")
    @GetMapping("/rules")
    public Result<List<RuleView>> listRules() {
        UserContext.requireAdmin();
        return Result.ok(service.listRules().stream().map(this::toView).toList());
    }

    @Operation(summary = "新增风控规则")
    @PostMapping("/rules")
    public Result<RuleView> createRule(@Valid @RequestBody RuleRequest request) {
        UserContext.requireAdmin();
        RiskRule saved = service.createRule(toRule(null, request));
        return Result.ok(toView(saved));
    }

    @Operation(summary = "更新风控规则")
    @PutMapping("/rules/{id}")
    public Result<RuleView> updateRule(@PathVariable("id") Long id,
                                       @Valid @RequestBody RuleRequest request) {
        UserContext.requireAdmin();
        RiskRule updated = service.updateRule(id, toRule(id, request));
        return Result.ok(toView(updated));
    }

    @Operation(summary = "启用或停用风控规则")
    @PutMapping("/rules/{id}/enabled")
    public Result<Void> setRuleEnabled(@PathVariable("id") Long id,
                                       @Valid @RequestBody EnabledRequest request) {
        UserContext.requireAdmin();
        service.setRuleEnabled(id, request.enabled());
        return Result.ok();
    }

    @Operation(summary = "删除风控规则")
    @DeleteMapping("/rules/{id}")
    public Result<Void> deleteRule(@PathVariable("id") Long id) {
        UserContext.requireAdmin();
        service.deleteRule(id);
        return Result.ok();
    }

    @Operation(summary = "黑名单列表")
    @GetMapping("/blacklist")
    public Result<List<BlacklistView>> listBlacklist() {
        UserContext.requireAdmin();
        return Result.ok(service.listBlacklist().stream().map(this::toView).toList());
    }

    @Operation(summary = "加入黑名单", description = "USER/IP 填原值，DEVICE/ID 填原始标识由服务端哈希后存储；同对象重复加入会更新原因与过期时间")
    @PostMapping("/blacklist")
    public Result<Void> addBlacklist(@Valid @RequestBody BlacklistRequest request) {
        UserContext.requireAdmin();
        service.addBlacklist(request.subjectType(), request.subjectValue(), request.reason(), request.expireAt());
        return Result.ok();
    }

    @Operation(summary = "移出黑名单")
    @DeleteMapping("/blacklist/{id}")
    public Result<Void> deleteBlacklist(@PathVariable("id") Long id) {
        UserContext.requireAdmin();
        service.deleteBlacklist(id);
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
        PageResult<RiskDecisionLog> result = service.pageDecisions(
                new RiskDecisionQuery(userId, orderNumber, decision, from, to), page, size);
        return Result.ok(PageResult.of(result.records().stream().map(this::toView).toList(),
                result.total(), result.page(), result.size()));
    }

    private RiskRule toRule(Long id, RuleRequest request) {
        return new RiskRule(id, request.ruleCode(), request.ruleName(), request.ruleType(), request.paramsJson(),
                request.action(), request.priority(), request.enabled(), request.description());
    }

    private RuleView toView(RiskRule rule) {
        return new RuleView(rule.id(), rule.ruleCode(), rule.ruleName(), rule.ruleType(), rule.paramsJson(),
                rule.action(), rule.priority(), rule.enabled(), rule.description());
    }

    private BlacklistView toView(RiskBlacklist item) {
        return new BlacklistView(item.id(), item.subjectType(), item.subjectValue(), item.reason(),
                item.expireAt(), item.enabled());
    }

    private DecisionView toView(RiskDecisionLog log) {
        return new DecisionView(log.id(), log.orderNumber(), log.userId(), log.decision(), log.ruleHits(),
                log.clientIp(), log.deviceHash(), log.captchaVerified(), log.createTime());
    }

    public record RuleRequest(
            @NotBlank(message = "规则编码不能为空") @Size(max = 64, message = "规则编码不能超过 64 个字符")
            String ruleCode,
            @NotBlank(message = "规则名称不能为空") @Size(max = 100, message = "规则名称不能超过 100 个字符")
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
