package com.ticket.notification.application;

import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.notification.application.port.UserContactProvider;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 收件人解析：Mock/SMS 继续使用稳定的假地址；SMTP 邮件在投递时读取用户真实邮箱并回写快照。
 * 在投递任务创建时不调用用户服务，避免用户服务短暂不可用阻塞站内信落库；
 * 查询失败按临时投递失败处理，无邮箱按永久失败处理。
 */
@Component
@RequiredArgsConstructor
public class NotificationRecipientResolver {

    private final NotificationChannelProperties properties;

    private final UserContactProvider contacts;

    public String resolve(Long userId, DeliveryChannel channel) {
        if (usesSmtpEmail(channel)) {
            return "";
        }
        return switch (channel) {
            case EMAIL -> "user" + userId + "@mock.tickets.local";
            case SMS -> "+86-000-" + userId;
        };
    }

    public boolean usesSmtpEmail(DeliveryChannel channel) {
        return channel == DeliveryChannel.EMAIL
                && properties.getEmail().getProvider() == NotificationChannelProperties.Email.Provider.SMTP;
    }

    /**
     * 投递时解析真实邮箱；调用失败抛临时异常，由 sender 计入熔断并重试；
     * 用户没有邮箱是不可恢复的收件人问题，直接永久失败。
     */
    public String resolveEmailAtDispatch(Long userId) {
        UserContactDTO contact;
        try {
            contact = contacts.getContact(userId);
        } catch (RuntimeException e) {
            throw new IllegalStateException("查询用户邮箱失败", e);
        }
        if (contact == null || contact.email() == null || contact.email().isBlank()) {
            throw new NotificationPermanentChannelException("用户未绑定邮箱，无法发送邮件");
        }
        return contact.email().trim();
    }
}
