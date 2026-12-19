package com.ticket.notification.infrastructure.channel;

import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.AddressException;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * SMTP 异常分类：4xx/连接/超时/鉴权故障可重试并计入熔断，
 * 收件人无效或普通 5xx 拒收属于永久失败，不重试也不影响渠道熔断。
 * SMTP 实现类（Angus/Jakarta）的 5xx 返回码通过反射读取，避免绑定具体实现。
 */
final class SmtpFailureClassifier {

    private SmtpFailureClassifier() {
    }

    static RuntimeException translate(Throwable error) {
        if (error instanceof NotificationPermanentChannelException permanent) {
            return permanent;
        }
        Throwable permanent = permanentCause(error);
        if (permanent != null) {
            return new NotificationPermanentChannelException("SMTP 永久失败：" + describe(permanent), permanent);
        }
        return new IllegalStateException("SMTP 发送失败：" + describe(error), error);
    }

    private static Throwable permanentCause(Throwable error) {
        Throwable permanent = null;
        for (Throwable current : flatten(error)) {
            if (current instanceof MailAuthenticationException || current instanceof AddressException) {
                return current instanceof AddressException ? current : null;
            }
            SendFailedException failed = current instanceof SendFailedException sendFailed ? sendFailed : null;
            if (failed != null && failed.getInvalidAddresses() != null && failed.getInvalidAddresses().length > 0) {
                permanent = current;
            }
            Integer code = smtpReturnCode(current);
            if (code != null) {
                // 530/534/535/538 是鉴权或 TLS 配置问题，属于运维故障，重试并计入熔断
                if (code == 530 || code == 534 || code == 535 || code == 538) {
                    return null;
                }
                if (code >= 400 && code <= 499) {
                    return null;
                }
                if (code >= 500 && code <= 599) {
                    permanent = current;
                }
            }
        }
        return permanent;
    }

    private static List<Throwable> flatten(Throwable error) {
        List<Throwable> result = new ArrayList<>();
        Set<Throwable> visited = new HashSet<>();
        collect(error, result, visited);
        return result;
    }

    private static void collect(Throwable current, List<Throwable> result, Set<Throwable> visited) {
        while (current != null && visited.add(current)) {
            result.add(current);
            if (current instanceof MailSendException sendFailure) {
                Exception[] nested = sendFailure.getMessageExceptions();
                if (nested != null) {
                    for (Exception item : nested) {
                        collect(item, result, visited);
                    }
                }
            }
            current = current.getCause();
        }
    }

    private static Integer smtpReturnCode(Throwable error) {
        String name = error.getClass().getSimpleName();
        if (!name.contains("SMTP") || !name.contains("Failed")) {
            return null;
        }
        try {
            Method method = error.getClass().getMethod("getReturnCode");
            Object value = method.invoke(error);
            return value instanceof Integer code ? code : null;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static String describe(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
