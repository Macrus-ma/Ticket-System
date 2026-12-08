package com.ticket.customize.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.ForbiddenException;
import com.ticket.customize.application.RateLimitRuleApplicationService;
import com.ticket.customize.interfaces.assembler.RateLimitRuleAssembler;
import com.ticket.customize.interfaces.dto.RateLimitRuleResponse;
import com.ticket.customize.interfaces.dto.RateLimitRuleSaveRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 网关限流规则管理接口。
 * <p>
 * 网关路由是 /api/customize/**，StripPrefix=1 剥掉 /api 后到达服务内的 /customize/admin/rules，
 * 所以外部实际调用路径是 /api/customize/admin/rules（例如 PUT /api/customize/admin/rules/{id}/enabled?enabled=0）。
 * </p>
 * <p>
 * 不提供内部 HTTP 接口给网关：规则只通过 Redis 传递（写穿），网关不依赖本服务的可用性。
 * </p>
 */
@RestController
@RequestMapping("/customize/admin/rules")
public class RateLimitRuleController {

    private final RateLimitRuleApplicationService rateLimitRuleApplicationService;
    private final RateLimitRuleAssembler rateLimitRuleAssembler;

    public RateLimitRuleController(RateLimitRuleApplicationService rateLimitRuleApplicationService,
                                   RateLimitRuleAssembler rateLimitRuleAssembler) {
        this.rateLimitRuleApplicationService = rateLimitRuleApplicationService;
        this.rateLimitRuleAssembler = rateLimitRuleAssembler;
    }

    @GetMapping
    public Result<List<RateLimitRuleResponse>> listRules() {
        requireAdmin();
        List<RateLimitRuleResponse> responses = rateLimitRuleApplicationService.listRules().stream()
                .map(rateLimitRuleAssembler::toResponse)
                .toList();
        return Result.ok(responses);
    }

    @PostMapping
    public Result<Long> createRule(@Valid @RequestBody RateLimitRuleSaveRequest request) {
        requireAdmin();
        return Result.ok(rateLimitRuleApplicationService.create(rateLimitRuleAssembler.toCommand(request)));
    }

    @PutMapping("/{id}")
    public Result<Void> updateRule(@PathVariable("id") Long id,
                                   @Valid @RequestBody RateLimitRuleSaveRequest request) {
        requireAdmin();
        rateLimitRuleApplicationService.update(id, rateLimitRuleAssembler.toCommand(request));
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<Void> deleteRule(@PathVariable("id") Long id) {
        requireAdmin();
        rateLimitRuleApplicationService.delete(id);
        return Result.ok();
    }

    /**
     * 启用/停用。单独一个接口而不是复用 PUT：列表页的开关只需要改一个字段，
     * 用完整 PUT 容易让前端漏传 paths/limit 等必填项。
     */
    @PutMapping("/{id}/enabled")
    public Result<Void> changeEnabled(@PathVariable("id") Long id,
                                      @RequestParam("enabled") boolean enabled) {
        requireAdmin();
        rateLimitRuleApplicationService.changeEnabled(id, enabled);
        return Result.ok();
    }

    /**
     * 网关负责 JWT 校验并注入角色；服务内再校验一次，避免绕过网关直连时管理接口裸奔。
     */
    private void requireAdmin() {
        if (!UserContext.isAdmin()) {
            throw new ForbiddenException("管理端接口需要 ADMIN 角色");
        }
    }
}
