package com.ticket.notification.infrastructure.channel;

import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import jakarta.mail.internet.AddressException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;

import java.net.SocketTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

class SmtpFailureClassifierTest {

    @Test
    @DisplayName("连接/超时/鉴权/4xx 与 535 鉴权失败按临时失败处理")
    void classifiesTemporaryErrors() {
        assertTemporary(new MailSendException("connect", new SocketTimeoutException("read timed out")));
        assertTemporary(new MailAuthenticationException("535 auth failed"));
        assertTemporary(new SMTPSendFailedException(450, "mailbox busy"));
        assertTemporary(new SMTPSendFailedException(421, "service unavailable"));
        assertTemporary(new SMTPSendFailedException(535, "authentication failed"));
    }

    @Test
    @DisplayName("收件人格式错误与普通 5xx 拒收按永久失败处理")
    void classifiesPermanentErrors() {
        assertPermanent(new AddressException("invalid address"));
        assertPermanent(new SMTPSendFailedException(550, "mailbox unavailable"));
        assertPermanent(new SMTPSendFailedException(554, "transaction failed"));
    }

    private void assertTemporary(Throwable error) {
        assertThat(SmtpFailureClassifier.translate(error))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(NotificationPermanentChannelException.class);
    }

    private void assertPermanent(Throwable error) {
        assertThat(SmtpFailureClassifier.translate(error))
                .isInstanceOf(NotificationPermanentChannelException.class);
    }

    /** 用同名的测试异常模拟 Angus 的 SMTP 返回码；分类器只依赖 getReturnCode 与类名。 */
    static class SMTPSendFailedException extends RuntimeException {
        private final int returnCode;

        SMTPSendFailedException(int returnCode, String message) {
            super(message);
            this.returnCode = returnCode;
        }

        public int getReturnCode() {
            return returnCode;
        }
    }
}
