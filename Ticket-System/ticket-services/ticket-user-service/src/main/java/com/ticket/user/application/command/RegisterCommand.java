package com.ticket.user.application.command;

/**
 * 注册命令。应用层入参独立于 HTTP DTO，避免应用层反向依赖接口层。
 */
public record RegisterCommand(
        String mobile,
        String password,
        String nickName,
        String captchaId,
        String captchaCode
) {
}
