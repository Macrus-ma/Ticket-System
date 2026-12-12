package com.ticket.agent.interfaces.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 聊天请求。type 缺省为 assistant，chatId 为空时新建会话；
 * model 可选，用于多模型切换（取值为 /agent/models 返回的 id），缺省用服务端默认模型。
 */
public record ChatRequest(
        String type,
        String chatId,
        @NotBlank(message = "消息内容不能为空")
        @Size(max = 2000, message = "单条消息不能超过 2000 字")
        String message,
        String model
) {
}
