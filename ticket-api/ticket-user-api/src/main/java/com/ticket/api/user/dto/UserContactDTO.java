package com.ticket.api.user.dto;

/**
 * 用户联系方式快照（仅服务间内部调用使用，不通过网关暴露）。
 * 通知服务据此解析真实收件人；调用方不得把字段写回响应或日志。
 */
public record UserContactDTO(
        Long id,
        String email,
        String mobile
) {
}
