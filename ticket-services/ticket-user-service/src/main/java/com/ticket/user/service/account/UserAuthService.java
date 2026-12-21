package com.ticket.user.service.account;

import com.ticket.user.dto.account.CaptchaResult;
import com.ticket.user.dto.account.LoginResult;
import com.ticket.user.dto.command.account.LoginCommand;
import com.ticket.user.dto.command.account.RegisterCommand;
import com.ticket.user.entity.account.User;

public interface UserAuthService {

    CaptchaResult issueCaptcha();

    /** 校验并消费图形验证码；供内部接口在下单风控挑战时调用 */
    boolean verifyCaptcha(String captchaId, String captchaCode);

    User register(RegisterCommand command);

    LoginResult login(LoginCommand command);

    void logout();

    void changePassword(String oldPassword, String newPassword);

    void changeStatus(Long userId, boolean enabled);
}
