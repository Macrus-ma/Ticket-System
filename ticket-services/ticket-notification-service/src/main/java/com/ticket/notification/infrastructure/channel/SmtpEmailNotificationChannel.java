package com.ticket.notification.infrastructure.channel;

import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationChannel;
import com.ticket.notification.domain.channel.NotificationChannelMessage;
import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;

/**
 * SMTP 邮件渠道。通过配置 provider=smtp 启用，使用 Spring Mail 发送
 * multipart/alternative（纯文本 + HTML）邮件；具体 SMTP 主机、端口、TLS 与鉴权由 spring.mail.* 配置。
 */
@Component
@ConditionalOnProperty(name = "ticket.notification.channels.email.provider", havingValue = "smtp")
public class SmtpEmailNotificationChannel implements NotificationChannel {

    private final JavaMailSender mailSender;

    private final NotificationChannelProperties.Email settings;

    private final NotificationEmailTemplate template;

    public SmtpEmailNotificationChannel(ObjectProvider<JavaMailSender> mailSenderProvider,
                                       NotificationChannelProperties properties,
                                       NotificationEmailTemplate template,
                                       @Value("${spring.mail.host:}") String mailHost) {
        this.mailSender = mailSenderProvider.getIfAvailable();
        this.settings = properties.getEmail();
        this.template = template;
        if (this.mailSender == null || mailHost == null || mailHost.isBlank()) {
            throw new IllegalStateException("SMTP 邮件渠道已启用，请配置 spring.mail.host（SMTP 服务地址）");
        }
        if (settings.getFrom() == null || settings.getFrom().isBlank()) {
            throw new IllegalStateException("SMTP 邮件渠道已启用，请配置 ticket.notification.channels.email.from（发件人地址）");
        }
    }

    @Override
    public DeliveryChannel channel() {
        return DeliveryChannel.EMAIL;
    }

    @Override
    public void send(NotificationChannelMessage message) {
        if (message.recipient() == null || message.recipient().isBlank()) {
            throw new NotificationPermanentChannelException("用户未绑定邮箱，无法发送邮件");
        }
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, StandardCharsets.UTF_8.name());
            if (settings.getFromName() == null || settings.getFromName().isBlank()) {
                helper.setFrom(settings.getFrom());
            } else {
                helper.setFrom(settings.getFrom(), settings.getFromName());
            }
            helper.setTo(message.recipient());
            helper.setSubject(message.title());
            helper.setText(template.plainText(message.title(), message.content()),
                    template.html(message.title(), message.content()));
            mailSender.send(mimeMessage);
        } catch (MailException | MessagingException | UnsupportedEncodingException e) {
            throw SmtpFailureClassifier.translate(e);
        }
    }
}
