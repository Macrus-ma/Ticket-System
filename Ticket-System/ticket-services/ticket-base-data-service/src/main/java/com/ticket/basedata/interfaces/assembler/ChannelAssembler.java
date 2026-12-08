package com.ticket.basedata.interfaces.assembler;

import com.ticket.basedata.application.command.ChannelSaveCommand;
import com.ticket.basedata.domain.model.Channel;
import com.ticket.basedata.interfaces.dto.ChannelPublicResponse;
import com.ticket.basedata.interfaces.dto.ChannelResponse;
import com.ticket.basedata.interfaces.dto.ChannelSaveRequest;

/**
 * 渠道装配器：领域模型 → 响应、HTTP DTO → 应用层命令。
 */
public final class ChannelAssembler {

    private ChannelAssembler() {
    }

    /** 管理端响应：保留公钥便于运营核对，但绝不带 tokenSecret */
    public static ChannelResponse toResponse(Channel channel) {
        return new ChannelResponse(channel.id(), channel.code(), channel.name(),
                channel.signPublicKey(), channel.status());
    }

    /** 内部响应：只保留验签必需字段 */
    public static ChannelPublicResponse toPublicResponse(Channel channel) {
        return new ChannelPublicResponse(channel.code(), channel.name(), channel.signPublicKey());
    }

    public static ChannelSaveCommand toCommand(ChannelSaveRequest request) {
        return new ChannelSaveCommand(request.code(), request.name(), request.signPublicKey(),
                request.tokenSecret(), request.status());
    }
}
