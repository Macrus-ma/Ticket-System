package com.ticket.user.interfaces.assembler;

import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.api.user.dto.UserDTO;
import com.ticket.user.application.CaptchaResult;
import com.ticket.user.application.LoginResult;
import com.ticket.user.application.command.CreateTicketUserCommand;
import com.ticket.user.application.command.LoginCommand;
import com.ticket.user.application.command.RegisterCommand;
import com.ticket.user.application.command.UpdateProfileCommand;
import com.ticket.user.domain.model.TicketUser;
import com.ticket.user.domain.model.User;
import com.ticket.user.interfaces.dto.CaptchaResponse;
import com.ticket.user.interfaces.dto.CreateTicketUserRequest;
import com.ticket.user.interfaces.dto.LoginRequest;
import com.ticket.user.interfaces.dto.LoginResponse;
import com.ticket.user.interfaces.dto.RegisterRequest;
import com.ticket.user.interfaces.dto.TicketUserResponse;
import com.ticket.user.interfaces.dto.UpdateProfileRequest;
import com.ticket.user.interfaces.dto.UserResponse;
import com.ticket.user.interfaces.dto.UserSummary;

/**
 * 接口层装配器：HTTP DTO、应用层命令、领域模型、跨服务 DTO 之间的转换都集中在这里。
 * 放在接口层而不是应用层，保证应用层不依赖 HTTP/Feign 契约。
 */
public final class UserAssembler {

    private UserAssembler() {
    }

    public static CaptchaResponse toCaptchaResponse(CaptchaResult result) {
        return new CaptchaResponse(result.captchaId(), result.imageBase64());
    }

    public static RegisterCommand toRegisterCommand(RegisterRequest request) {
        return new RegisterCommand(request.mobile(), request.email(), request.password(), request.nickName(),
                request.captchaId(), request.captchaCode());
    }

    public static LoginCommand toLoginCommand(LoginRequest request) {
        // account 为新的统一账号字段，mobile 仅用于兼容旧客户端；两者都由应用层统一归一化
        return new LoginCommand(request.account(), request.mobile(), request.password(), request.channelCode());
    }

    public static UpdateProfileCommand toUpdateProfileCommand(UpdateProfileRequest request) {
        return new UpdateProfileCommand(request.nickName(), request.avatar());
    }

    public static CreateTicketUserCommand toCreateTicketUserCommand(CreateTicketUserRequest request) {
        return new CreateTicketUserCommand(request.name(), request.idType(), request.idNumber(), request.mobile());
    }

    public static LoginResponse toLoginResponse(LoginResult result) {
        return new LoginResponse(result.token(), toUserSummary(result.user()));
    }

    public static UserSummary toUserSummary(User user) {
        return new UserSummary(user.id(), user.mobile(), user.nickName(), user.avatar(), user.role());
    }

    public static UserResponse toUserResponse(User user) {
        // email 可能为 null（手机号注册未绑定邮箱），前端按“未绑定”展示即可
        return new UserResponse(user.id(), user.mobile(), user.nickName(), user.avatar(), user.email(),
                user.role(), user.status());
    }

    /** 内部接口：用户基础信息，不含密码 */
    public static UserDTO toUserDTO(User user) {
        return new UserDTO(user.id(), user.mobile(), user.nickName(), user.avatar(), user.role(), user.status(),
                user.createTime());
    }

    /** 内部接口：通知服务解析真实收件人，禁止网关直接暴露 */
    public static UserContactDTO toUserContactDTO(User user) {
        return new UserContactDTO(user.id(), user.email(), user.mobile());
    }

    /** 对外列表：只暴露脱敏证件号 */
    public static TicketUserResponse toTicketUserResponse(TicketUser ticketUser) {
        return new TicketUserResponse(ticketUser.id(), ticketUser.name(), ticketUser.idType(),
                ticketUser.idMasked(), ticketUser.mobile());
    }

    /** 内部接口：返回明文证件号，供下单快照与归属校验使用 */
    public static TicketUserDTO toTicketUserDTO(TicketUser ticketUser) {
        return new TicketUserDTO(ticketUser.id(), ticketUser.userId(), ticketUser.name(),
                ticketUser.idType(), ticketUser.idNumber(), ticketUser.mobile());
    }
}
