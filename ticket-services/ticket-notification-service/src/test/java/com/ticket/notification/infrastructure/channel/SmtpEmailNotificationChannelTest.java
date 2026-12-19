package com.ticket.notification.infrastructure.channel;

import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationChannelMessage;
import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.io.InputStream;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SmtpEmailNotificationChannelTest {

    @Test
    @DisplayName("SMTP 渠道通过 Spring Mail 发送 HTML/纯文本邮件并设置发件人与主题")
    void sendsMultipartMail() throws Exception {
        FakeMailSender mailSender = new FakeMailSender();
        SmtpEmailNotificationChannel channel = channel(mailSender, "localhost");

        channel.send(message("buyer@example.test", "出票成功", "订单已出票"));

        assertThat(mailSender.last).isNotNull();
        assertThat(mailSender.last.getSubject()).isEqualTo("出票成功");
        assertThat(((InternetAddress) mailSender.last.getAllRecipients()[0]).getAddress())
                .isEqualTo("buyer@example.test");
        assertThat(mailSender.last.getFrom()[0].toString()).contains("Ticket System");
        assertThat(mailSender.last.getContentType()).contains("multipart");
    }

    @Test
    @DisplayName("空收件人不调用 SMTP，直接按永久失败处理")
    void blankRecipientFailsPermanently() {
        FakeMailSender mailSender = new FakeMailSender();
        SmtpEmailNotificationChannel channel = channel(mailSender, "localhost");

        assertThatThrownBy(() -> channel.send(message(" ", "出票成功", "订单已出票")))
                .isInstanceOf(NotificationPermanentChannelException.class);
        assertThat(mailSender.last).isNull();
    }

    @Test
    @DisplayName("SMTP 5xx 转永久失败，4xx/超时转临时失败")
    void translatesSmtpFailures() {
        FakeMailSender permanentSender = new FakeMailSender();
        permanentSender.failure = new MailSendException("550", new SmtpFailureClassifierTest.SMTPSendFailedException(550, "mailbox unavailable"));
        assertThatThrownBy(() -> channel(permanentSender, "localhost")
                .send(message("buyer@example.test", "出票成功", "订单已出票")))
                .isInstanceOf(NotificationPermanentChannelException.class);

        FakeMailSender temporarySender = new FakeMailSender();
        temporarySender.failure = new MailSendException("450", new SmtpFailureClassifierTest.SMTPSendFailedException(450, "busy"));
        assertThatThrownBy(() -> channel(temporarySender, "localhost")
                .send(message("buyer@example.test", "出票成功", "订单已出票")))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(NotificationPermanentChannelException.class);
    }

    @Test
    @DisplayName("provider=smtp 但缺少 spring.mail.host 时启动期明确失败")
    void failsFastWithoutMailHost() {
        FakeMailSender mailSender = new FakeMailSender();
        assertThatThrownBy(() -> channel(mailSender, " "))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("spring.mail.host");
    }

    private SmtpEmailNotificationChannel channel(FakeMailSender mailSender, String host) {
        NotificationChannelProperties properties = new NotificationChannelProperties();
        properties.getEmail().setProvider(NotificationChannelProperties.Email.Provider.SMTP);
        properties.getEmail().setFrom("no-reply@example.test");
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory(Map.of("mailSender", mailSender));
        return new SmtpEmailNotificationChannel(beanFactory.getBeanProvider(JavaMailSender.class),
                properties, new NotificationEmailTemplate(), host);
    }

    private NotificationChannelMessage message(String recipient, String title, String content) {
        return new NotificationChannelMessage(1L, "TICKET_ISSUED:ORD-1", 7L, DeliveryChannel.EMAIL,
                recipient, title, content);
    }

    private static final class FakeMailSender implements JavaMailSender {

        private MimeMessage last;

        private RuntimeException failure;

        @Override
        public MimeMessage createMimeMessage() {
            return new MimeMessage(Session.getInstance(new Properties()));
        }

        @Override
        public MimeMessage createMimeMessage(InputStream contentStream) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void send(MimeMessage... mimeMessages) {
            if (failure != null) {
                throw failure;
            }
            try {
                mimeMessages[0].saveChanges();
            } catch (Exception e) {
                throw new IllegalStateException("保存测试邮件失败", e);
            }
            last = mimeMessages[0];
        }

        @Override
        public void send(SimpleMailMessage... simpleMessages) {
            throw new UnsupportedOperationException();
        }
    }
}
