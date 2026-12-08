package com.ticket.user.application.command;

/**
 * 登录命令。
 */
public record LoginCommand(String mobile, String password) {
}
