package com.ticket.basedata.application.command;

/**
 * 渠道保存命令（新增/编辑共用）。应用层入参独立于 HTTP DTO，避免应用层反向依赖接口层。
 */
public record ChannelSaveCommand(
        String code,
        String name,
        String signPublicKey,
        String tokenSecret,
        Integer status
) {
}
