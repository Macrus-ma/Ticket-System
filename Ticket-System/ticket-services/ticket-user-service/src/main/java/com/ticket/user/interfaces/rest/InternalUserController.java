package com.ticket.user.interfaces.rest;

import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.api.user.dto.UserDTO;
import com.ticket.common.core.api.Result;
import com.ticket.user.application.TicketUserApplicationService;
import com.ticket.user.application.UserProfileApplicationService;
import com.ticket.user.interfaces.assembler.UserAssembler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 服务间内部接口。路径必须与 ticket-api 的 UserClient 完全一致，否则 Feign 调用 404。
 * 网关会屏蔽 /internal/**，服务端由 InternalTokenInterceptor 校验 X-Internal-Token。
 */
@Tag(name = "内部-用户")
@RestController
@RequestMapping("/internal")
public class InternalUserController {

    private final UserProfileApplicationService userProfileApplicationService;
    private final TicketUserApplicationService ticketUserApplicationService;

    public InternalUserController(UserProfileApplicationService userProfileApplicationService,
                                  TicketUserApplicationService ticketUserApplicationService) {
        this.userProfileApplicationService = userProfileApplicationService;
        this.ticketUserApplicationService = ticketUserApplicationService;
    }

    @Operation(summary = "按 ID 查询用户（内部）")
    @GetMapping("/users/{id}")
    public Result<UserDTO> getUser(@PathVariable("id") Long id) {
        return Result.ok(UserAssembler.toUserDTO(userProfileApplicationService.getById(id)));
    }

    @Operation(summary = "按手机号查询用户（内部）")
    @GetMapping("/users/by-mobile")
    public Result<UserDTO> getUserByMobile(@RequestParam("mobile") String mobile) {
        return Result.ok(UserAssembler.toUserDTO(userProfileApplicationService.getByMobile(mobile)));
    }

    @Operation(summary = "按 ID 查询购票人（内部，返回解密后的证件号）")
    @GetMapping("/ticket-users/{id}")
    public Result<TicketUserDTO> getTicketUser(@PathVariable("id") Long id) {
        return Result.ok(UserAssembler.toTicketUserDTO(ticketUserApplicationService.getById(id)));
    }

    @Operation(summary = "按用户查询购票人列表（内部，返回解密后的证件号）")
    @GetMapping("/ticket-users")
    public Result<List<TicketUserDTO>> listTicketUsers(@RequestParam("userId") Long userId) {
        List<TicketUserDTO> ticketUsers = ticketUserApplicationService.listByUserId(userId).stream()
                .map(UserAssembler::toTicketUserDTO)
                .toList();
        return Result.ok(ticketUsers);
    }
}
