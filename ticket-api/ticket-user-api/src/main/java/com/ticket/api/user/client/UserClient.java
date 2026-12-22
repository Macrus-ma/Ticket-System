package com.ticket.api.user.client;

import com.ticket.api.user.dto.CaptchaVerifyCommand;
import com.ticket.api.user.dto.TicketUserBatchQuery;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.api.user.dto.UserDTO;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 用户服务内部接口。只允许服务间调用，网关不会暴露 /internal 路径。
 */
@FeignClient(name = "ticket-user-service")
public interface UserClient {

    /** 查询用户基础信息（不含密码、完整手机号等敏感字段） */
    @GetMapping("/internal/users/{id}")
    Result<UserDTO> getUser(@PathVariable("id") Long id);

    /** 按手机号查询用户 */
    @GetMapping("/internal/users/by-mobile")
    Result<UserDTO> getUserByMobile(@RequestParam("mobile") String mobile);

    /** 查询用户联系方式，供通知服务按真实邮箱/手机发送站外通知 */
    @GetMapping("/internal/users/{id}/contact")
    Result<UserContactDTO> getUserContact(@PathVariable("id") Long id);

    /** 按 ID 查询购票人实名信息 */
    @GetMapping("/internal/ticket-users/{id}")
    Result<TicketUserDTO> getTicketUser(@PathVariable("id") Long id);

    /** 查询指定用户名下的全部购票人 */
    @GetMapping("/internal/ticket-users")
    Result<List<TicketUserDTO>> listTicketUsers(@RequestParam("userId") Long userId);

    /** 仅查询本次订单指定且属于该用户的购票人。 */
    @PostMapping("/internal/ticket-users/batch")
    Result<List<TicketUserDTO>> batchTicketUsers(@RequestBody TicketUserBatchQuery query);

    /** 校验并消费图形验证码，供票务服务在下单风控挑战时使用 */
    @PostMapping("/internal/captcha/verify")
    Result<Boolean> verifyCaptcha(@RequestBody CaptchaVerifyCommand command);
}
