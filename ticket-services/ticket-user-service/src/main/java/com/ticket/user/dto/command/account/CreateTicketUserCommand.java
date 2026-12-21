package com.ticket.user.dto.command.account;

/**
 * 新增购票人命令。证件号为明文，应用层负责调用领域规则做脱敏，仓储负责加密落库。
 */
public record CreateTicketUserCommand(
        String name,
        Integer idType,
        String idNumber,
        String mobile
) {
}
