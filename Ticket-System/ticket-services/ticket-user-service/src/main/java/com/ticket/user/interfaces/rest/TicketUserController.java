package com.ticket.user.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.user.application.TicketUserApplicationService;
import com.ticket.user.domain.model.TicketUser;
import com.ticket.user.interfaces.assembler.UserAssembler;
import com.ticket.user.interfaces.dto.CreateTicketUserRequest;
import com.ticket.user.interfaces.dto.TicketUserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 我的购票人管理。列表接口只返回脱敏证件号。
 */
@Tag(name = "购票人")
@RestController
@RequestMapping("/user/ticket-users")
public class TicketUserController {

    private final TicketUserApplicationService ticketUserApplicationService;

    public TicketUserController(TicketUserApplicationService ticketUserApplicationService) {
        this.ticketUserApplicationService = ticketUserApplicationService;
    }

    @Operation(summary = "我的购票人列表（证件号脱敏）")
    @GetMapping
    public Result<List<TicketUserResponse>> list() {
        List<TicketUserResponse> responses = ticketUserApplicationService.listMine().stream()
                .map(UserAssembler::toTicketUserResponse)
                .toList();
        return Result.ok(responses);
    }

    @Operation(summary = "新增购票人", description = "证件号 AES-GCM 加密落库，单用户最多 10 个")
    @PostMapping
    public Result<TicketUserResponse> create(@Valid @RequestBody CreateTicketUserRequest request) {
        TicketUser ticketUser = ticketUserApplicationService.create(
                UserAssembler.toCreateTicketUserCommand(request));
        return Result.ok(UserAssembler.toTicketUserResponse(ticketUser));
    }

    @Operation(summary = "删除购票人", description = "逻辑删除，只能删除属于自己的购票人")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable("id") Long id) {
        ticketUserApplicationService.delete(id);
        return Result.ok();
    }
}
