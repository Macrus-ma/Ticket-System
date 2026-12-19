package com.ticket.notification.application;

import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationRecipientResolverTest {

    @Test
    @DisplayName("默认 Mock 模式继续生成稳定假地址且不调用用户服务")
    void mockProviderKeepsFakeRecipients() {
        NotificationChannelProperties properties = new NotificationChannelProperties();
        AtomicInteger calls = new AtomicInteger();
        NotificationRecipientResolver resolver = new NotificationRecipientResolver(properties, userId -> {
            calls.incrementAndGet();
            return new UserContactDTO(userId, "real@example.test", null);
        });

        assertThat(resolver.resolve(7L, DeliveryChannel.EMAIL)).isEqualTo("user7@mock.tickets.local");
        assertThat(resolver.resolve(7L, DeliveryChannel.SMS)).isEqualTo("+86-000-7");
        assertThat(resolver.usesSmtpEmail(DeliveryChannel.EMAIL)).isFalse();
        assertThat(calls).hasValue(0);
    }

    @Test
    @DisplayName("SMTP 模式创建任务时不调用用户服务，投递时解析真实邮箱并去除首尾空白")
    void smtpResolvesEmailAtDispatch() {
        NotificationChannelProperties properties = smtpProperties();
        AtomicInteger calls = new AtomicInteger();
        NotificationRecipientResolver resolver = new NotificationRecipientResolver(properties, userId -> {
            calls.incrementAndGet();
            return new UserContactDTO(userId, "  real@example.test  ", null);
        });

        assertThat(resolver.resolve(7L, DeliveryChannel.EMAIL)).isEmpty();
        assertThat(resolver.usesSmtpEmail(DeliveryChannel.EMAIL)).isTrue();
        assertThat(resolver.usesSmtpEmail(DeliveryChannel.SMS)).isFalse();
        assertThat(calls).hasValue(0);

        assertThat(resolver.resolveEmailAtDispatch(7L)).isEqualTo("real@example.test");
        assertThat(calls).hasValue(1);
    }

    @Test
    @DisplayName("用户没有邮箱按永久失败处理，查询异常按临时失败处理")
    void missingEmailIsPermanentAndLookupFailureIsTemporary() {
        NotificationChannelProperties properties = smtpProperties();
        NotificationRecipientResolver noEmail = new NotificationRecipientResolver(properties,
                userId -> new UserContactDTO(userId, "   ", null));
        assertThatThrownBy(() -> noEmail.resolveEmailAtDispatch(7L))
                .isInstanceOf(NotificationPermanentChannelException.class)
                .hasMessageContaining("未绑定邮箱");

        NotificationRecipientResolver lookupFailed = new NotificationRecipientResolver(properties, userId -> {
            throw new IllegalStateException("用户服务不可用");
        });
        assertThatThrownBy(() -> lookupFailed.resolveEmailAtDispatch(7L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("查询用户邮箱失败")
                .isNotInstanceOf(NotificationPermanentChannelException.class);
    }

    private NotificationChannelProperties smtpProperties() {
        NotificationChannelProperties properties = new NotificationChannelProperties();
        properties.getEmail().setProvider(NotificationChannelProperties.Email.Provider.SMTP);
        return properties;
    }
}
