package com.ticket.notification.application.port;

import com.ticket.api.user.dto.UserContactDTO;

/**
 * 真实收件人查询端口。SMTP 邮件在投递时按用户读取联系方式，
 * 应用层不直接依赖 Feign 契约。
 */
public interface UserContactProvider {

    UserContactDTO getContact(Long userId);
}
