package com.ticket.user.application.command;

/**
 * 登录命令。
 * <p>
 * {@code account} 是新的统一登录账号（手机号或邮箱），{@code mobile} 为兼容旧客户端保留：
 * 应用层优先使用 account，account 为空时才回退到 mobile。
 * {@code channelCode} 表示渠道登录，为空即普通登录。
 * </p>
 */
public record LoginCommand(
        String account,
        String mobile,
        String password,
        String channelCode
) {
}
