package com.ticket.user.interfaces.rest;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.user.domain.model.User;
import com.ticket.user.interfaces.assembler.UserAssembler;
import com.ticket.user.interfaces.dto.UpdateUserRoleRequest;
import com.ticket.user.interfaces.dto.UserResponse;
import com.ticket.user.application.UserAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户管理端接口：搜索用户、调整角色。角色变更会影响网关签发 token 中的角色声明，前端需重新登录。
 */
@Tag(name = "用户-管理端", description = "用户搜索与角色管理（仅 ADMIN）")
@RestController
@RequestMapping("/user/admin")
public class UserAdminController {

    private final UserAdminService userAdminService;

    public UserAdminController(UserAdminService userAdminService) {
        this.userAdminService = userAdminService;
    }

    @Operation(summary = "搜索用户", description = "按手机号/昵称/邮箱模糊搜索或用户ID精确搜索，仅 ADMIN")
    @GetMapping("/users")
    public Result<PageResult<UserResponse>> searchUsers(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "10") int size) {
        UserContext.requireAdmin();
        PageResult<User> result = userAdminService.searchUsers(keyword, page, size);
        return Result.ok(PageResult.of(result.records().stream().map(UserAssembler::toUserResponse).toList(),
                result.total(), result.page(), result.size()));
    }

    @Operation(summary = "调整用户角色", description = "支持 USER/CHECKER/ADMIN，变更后目标用户需重新登录；不能修改自己的角色")
    @PutMapping("/users/{userId}/role")
    public Result<UserResponse> changeRole(@PathVariable("userId") Long userId,
                                           @Valid @RequestBody UpdateUserRoleRequest request) {
        return Result.ok(UserAssembler.toUserResponse(
                userAdminService.changeRole(userId, request.role())));
    }
}
