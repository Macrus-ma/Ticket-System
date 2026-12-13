package com.ticket.user.service;

import com.ticket.user.application.CaptchaResult;
import com.ticket.user.application.LoginResult;
import com.ticket.user.application.command.LoginCommand;
import com.ticket.user.application.command.RegisterCommand;
import com.ticket.user.domain.model.User;

public interface UserAuthService {

    CaptchaResult issueCaptcha();

    User register(RegisterCommand command);

    LoginResult login(LoginCommand command);

    void logout();

    void changePassword(String oldPassword, String newPassword);

    void changeStatus(Long userId, boolean enabled);
}
