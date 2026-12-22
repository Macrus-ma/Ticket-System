package com.ticket.user.controller.account;

import com.ticket.api.user.dto.CaptchaVerifyCommand;
import com.ticket.api.user.dto.TicketUserBatchQuery;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.api.user.dto.UserDTO;
import com.ticket.common.core.api.Result;
import com.ticket.user.converter.account.UserAssembler;
import com.ticket.user.service.account.TicketUserService;
import com.ticket.user.service.account.UserAuthService;
import com.ticket.user.service.account.UserProfileService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 服务间内部接口。路径必须与 ticket-api 的 UserClient 完全一致，否则 Feign 调用 404。
 * 网关会屏蔽 /internal/**，服务端校验调用方的短期服务身份。
 */
@Tag(name = "内部-用户")
@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
public class InternalUserController {

    private final UserProfileService userProfileService;
    private final TicketUserService ticketUserService;
    private final UserAuthService userAuthService;

    @Operation(summary = "按 ID 查询用户（内部）")
    @GetMapping("/users/{id}")
    public Result<UserDTO> getUser(@PathVariable("id") Long id) {
        return Result.ok(UserAssembler.toUserDTO(userProfileService.getById(id)));
    }

    @Operation(summary = "按手机号查询用户（内部）")
    @GetMapping("/users/by-mobile")
    public Result<UserDTO> getUserByMobile(@RequestParam("mobile") String mobile) {
        return Result.ok(UserAssembler.toUserDTO(userProfileService.getByMobile(mobile)));
    }

    @Operation(summary = "按 ID 查询用户联系方式（内部，仅服务间调用）")
    @GetMapping("/users/{id}/contact")
    public Result<UserContactDTO> getUserContact(@PathVariable("id") Long id) {
        return Result.ok(UserAssembler.toUserContactDTO(userProfileService.getById(id)));
    }

    @Operation(summary = "按 ID 查询购票人（内部，返回解密后的证件号）")
    @GetMapping("/ticket-users/{id}")
    public Result<TicketUserDTO> getTicketUser(@PathVariable("id") Long id) {
        return Result.ok(UserAssembler.toTicketUserDTO(ticketUserService.getById(id)));
    }

    @Operation(summary = "按用户查询购票人列表（内部，返回解密后的证件号）")
    @GetMapping("/ticket-users")
    public Result<List<TicketUserDTO>> listTicketUsers(@RequestParam("userId") Long userId) {
        List<TicketUserDTO> ticketUsers = ticketUserService.listByUserId(userId).stream().
                map(UserAssembler::toTicketUserDTO).
                toList();
        return Result.ok(ticketUsers);
    }

    @Operation(summary = "按下单顺序查询指定购票人（内部）")
    @PostMapping("/ticket-users/batch")
    public Result<List<TicketUserDTO>> batchTicketUsers(
            @Valid
            @RequestBody TicketUserBatchQuery query) {
        return Result.ok(ticketUserService.listSelected(query.userId(), query.ticketUserIds()).stream().
                map(UserAssembler::toTicketUserDTO).
                toList());
    }

    @Operation(summary = "校验并消费图形验证码（内部）", description = "供票务服务在下单风控挑战时使用，验证码一次性消费")
    @PostMapping("/captcha/verify")
    public Result<Boolean> verifyCaptcha(@Valid
                                         @RequestBody CaptchaVerifyCommand command) {
        return Result.ok(userAuthService.verifyCaptcha(command.captchaId(), command.captchaCode()));
    }
}
