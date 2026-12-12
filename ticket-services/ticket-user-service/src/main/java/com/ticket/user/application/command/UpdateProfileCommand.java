package com.ticket.user.application.command;

/**
 * 资料更新命令。字段为 null 表示不修改。
 */
public record UpdateProfileCommand(String nickName, String avatar) {
}
