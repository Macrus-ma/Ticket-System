package com.ticket.notification.application;

import com.ticket.notification.domain.channel.DeliveryChannel;
import org.springframework.stereotype.Component;

/**
 * Mock 渠道的收件人解析。当前不调用用户服务，使用用户ID生成稳定假地址；
 * 接入真实邮件/短信供应商时替换为从用户联系方式读取，投递记录保存解析后的快照。
 */
@Component
public class NotificationRecipientResolver {

    public String resolve(Long userId, DeliveryChannel channel) {
        return switch (channel) {
            case EMAIL -> "user" + userId + "@mock.tickets.local";
            case SMS -> "+86-000-" + userId;
        };
    }
}
