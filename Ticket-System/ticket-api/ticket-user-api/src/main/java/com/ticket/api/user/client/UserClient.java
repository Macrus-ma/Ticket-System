package com.ticket.api.user.client;

import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.api.user.dto.UserDTO;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 用户服务内部接口。只允许服务间调用，网关不会暴露 /internal 路径。
 */
@FeignClient(name = "ticket-user-service")
public interface UserClient {

    @GetMapping("/internal/users/{id}")
    Result<UserDTO> getUser(@PathVariable("id") Long id);

    @GetMapping("/internal/users/by-mobile")
    Result<UserDTO> getUserByMobile(@RequestParam("mobile") String mobile);

    @GetMapping("/internal/ticket-users/{id}")
    Result<TicketUserDTO> getTicketUser(@PathVariable("id") Long id);

    @GetMapping("/internal/ticket-users")
    Result<List<TicketUserDTO>> listTicketUsers(@RequestParam("userId") Long userId);
}
