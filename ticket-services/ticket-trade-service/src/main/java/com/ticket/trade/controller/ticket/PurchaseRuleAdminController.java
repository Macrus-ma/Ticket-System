package com.ticket.trade.controller.ticket;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.trade.config.ticket.TicketProperties;
import com.ticket.trade.entity.ticket.PurchaseRule;
import com.ticket.trade.service.ticket.PurchaseRuleAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 节目级限购/核销时间窗覆盖的管理端接口，仅 ADMIN 可调用。
 */
@Tag(name = "票务服务-管理端-限购规则", description = "节目级限购数量与核销时间窗覆盖")
@RestController
@RequestMapping("/ticket/admin/purchase-rules")
@RequiredArgsConstructor
public class PurchaseRuleAdminController {

    private final PurchaseRuleAdminService purchaseRuleAdminService;
    private final TicketProperties properties;

    @Operation(summary = "查询默认规则与节目覆盖")
    @GetMapping
    public Result<RuleSetView> list() {
        UserContext.requireAdmin();
        List<OverrideView> overrides = purchaseRuleAdminService.listOverrides().stream().
                map(rule -> new OverrideView(rule.getProgramId(), rule.getMaxPerAccount(), rule.getMaxPerId(),
                        rule.getVerifyEarlyMinutes(), rule.getVerifyLateMinutes())).
                toList();
        DefaultsView defaults = new DefaultsView(properties.getQuota().getMaxPerAccount(),
                properties.getQuota().getMaxPerId(), properties.getVerify().getEarlyMinutes(),
                properties.getVerify().getLateMinutes());
        return Result.ok(new RuleSetView(defaults, overrides));
    }

    @Operation(summary = "新增或更新节目覆盖", description = "未填写的字段使用全局默认；至少填写一项")
    @PutMapping("/{programId}")
    public Result<Void> save(@PathVariable("programId") Long programId,
                             @Valid
                             @RequestBody RuleRequest request) {
        UserContext.requireAdmin();
        purchaseRuleAdminService.save(programId, PurchaseRule.builder().
                programId(programId).
                maxPerAccount(request.maxPerAccount()).
                maxPerId(request.maxPerId()).
                verifyEarlyMinutes(request.verifyEarlyMinutes()).
                verifyLateMinutes(request.verifyLateMinutes()).
                build());
        return Result.ok();
    }

    @Operation(summary = "删除节目覆盖", description = "删除后该节目恢复全局默认")
    @DeleteMapping("/{programId}")
    public Result<Void> delete(@PathVariable("programId") Long programId) {
        UserContext.requireAdmin();
        purchaseRuleAdminService.delete(programId);
        return Result.ok();
    }

    public record RuleRequest(
            @Min(value = 1, message = "每账号限购至少 1 张")
            @Max(value = 6, message = "每账号限购最多 6 张")
            Integer maxPerAccount,
            @Min(value = 1, message = "每证件限购至少 1 张")
            @Max(value = 6, message = "每证件限购最多 6 张")
            Integer maxPerId,
            @Min(value = 0, message = "开演前可核销分钟数不能为负")
            @Max(value = 1440, message = "开演前可核销分钟数最多 1440")
            Integer verifyEarlyMinutes,
            @Min(value = 0, message = "开演后可核销分钟数不能为负")
            @Max(value = 1440, message = "开演后可核销分钟数最多 1440")
            Integer verifyLateMinutes) {
    }

    public record DefaultsView(int maxPerAccount, int maxPerId, int verifyEarlyMinutes, int verifyLateMinutes) {
    }

    public record OverrideView(Long programId, Integer maxPerAccount, Integer maxPerId,
                               Integer verifyEarlyMinutes, Integer verifyLateMinutes) {
    }

    public record RuleSetView(DefaultsView defaults, List<OverrideView> overrides) {
    }
}
