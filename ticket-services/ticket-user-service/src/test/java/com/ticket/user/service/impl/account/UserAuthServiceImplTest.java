package com.ticket.user.service.impl.account;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.security.jwt.JwtProperties;
import com.ticket.common.security.jwt.JwtTokenProvider;
import com.ticket.user.dto.command.account.LoginCommand;
import com.ticket.user.dto.command.account.RegisterCommand;
import com.ticket.user.entity.account.User;
import com.ticket.user.repository.account.*;
import com.ticket.user.rule.account.CaptchaGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserAuthServiceImplTest {

    private final CaptchaGenerator generator = mock(CaptchaGenerator.class);
    private final UserRepository users = mock(UserRepository.class);
    private final LoginSessionRepository sessions = mock(LoginSessionRepository.class);
    private final CaptchaRepository captcha = mock(CaptchaRepository.class);
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(4);
    private final JwtProperties properties = new JwtProperties();
    private final JwtTokenProvider tokens;
    private final UserAuthServiceImpl auth;
    private final String email = "buyer@example.test";
    private final String password = "Ticket" + UUID.randomUUID().toString().substring(0, 8) + "3";

    UserAuthServiceImplTest() {
        properties.setSecret(UUID.randomUUID().toString());
        properties.setExpireMinutes(17);
        tokens = new JwtTokenProvider(properties);
        auth = new UserAuthServiceImpl(users, captcha, sessions, mock(ChannelCacheReader.class),
                passwords, tokens, properties, generator);
    }

    @AfterEach
    void clearIdentity() {
        UserContext.clear();
    }

    @Test
    void loginBindsSessionAndPasswordChangeRevokesAll() {
        var registration = new RegisterCommand(null, email, password, null, null, null);
        User buyer = auth.register(registration);
        verify(users).save(buyer);
        assertTrue(passwords.matches(password, buyer.password()));
        when(users.existsByEmail(email)).thenReturn(true);
        assertThrows(BusinessException.class, () -> auth.register(registration));
        when(users.findByEmail(email)).thenReturn(Optional.of(buyer));
        when(users.lockById(buyer.id())).thenReturn(Optional.of(buyer));
        var login = auth.login(new LoginCommand("Buyer@example.test", null, password, null));
        var identity = tokens.parse(login.token());
        assertEquals(buyer.id(), identity.userId());
        verify(sessions).saveSession(buyer.id(), identity.sessionId(), Duration.ofMinutes(17));
        verify(sessions).clearFailure(email);
        UserContext.set(identity);
        assertThrows(BusinessException.class, () -> auth.changePassword("invalid", password));
        verify(sessions, never()).revokeAll(anyLong());
        auth.changePassword(password, password + "2");
        verify(users).updatePassword(eq(buyer.id()), argThat(hash -> passwords.matches(password + "2", hash)));
        verify(sessions).revokeAll(buyer.id());
        auth.logout();
        verify(sessions).deleteSession(buyer.id(), identity.sessionId());
    }

    @Test
    void captchaPrecedesMobileUniquenessAndLockedAccountCannotLogin() {
        String phone = "13900000001";
        var command = new RegisterCommand(phone, null, password, null, "id", "code");
        assertThrows(BusinessException.class, () -> auth.register(command));
        verifyNoInteractions(users);
        when(captcha.verifyAndRemove("id", "code")).thenReturn(true);
        User buyer = auth.register(command);
        when(users.findByMobile(phone)).thenReturn(Optional.of(buyer));
        when(users.lockById(buyer.id())).thenReturn(Optional.of(buyer));
        when(sessions.incrementFailure(phone)).thenReturn(5);
        assertThrows(BusinessException.class, () -> auth.login(new LoginCommand(null, phone, "wrong", null)));
        verify(sessions).incrementFailure(phone);
        when(sessions.getFailureCount(phone)).thenReturn(5);
        assertThrows(BusinessException.class, () -> auth.login(new LoginCommand(phone, null, password, null)));
        verify(users, times(1)).findByMobile(phone);
        verify(sessions, never()).saveSession(anyLong(), anyString(), any());
    }

    @Test
    void rejectsInvalidRegistrationBeforePersistence() {
        var missing = new RegisterCommand(null, null, password, null, null, null);
        var weak = new RegisterCommand(null, email, "12345678", null, null, null);
        for (var request : List.of(missing, weak)) {
            assertEquals(ResultCode.PARAM_INVALID.getCode(),
                    assertThrows(BusinessException.class, () -> auth.register(request)).getCode());
        }
        verifyNoInteractions(users, captcha);
    }

    @Test
    void disabledUserCannotOpenSessionOrChangePassword() {
        var user = new User(11L, null, passwords.encode(password), "测试", "", email, "USER", 0, null);
        when(users.findByEmail(email)).thenReturn(Optional.of(user));
        when(users.lockById(11L)).thenReturn(Optional.of(user));
        var command = new LoginCommand(email, null, password, null);
        assertEquals(ResultCode.ACCOUNT_DISABLED.getCode(),
                assertThrows(BusinessException.class, () -> auth.login(command)).getCode());
        UserContext.set(new CurrentUser(11L, "USER", null, "s"));
        assertEquals(ResultCode.ACCOUNT_DISABLED.getCode(),
                assertThrows(BusinessException.class, () -> auth.changePassword(password, password + "2")).getCode());
        verify(sessions, never()).saveSession(anyLong(), anyString(), any());
        verify(users, never()).updatePassword(anyLong(), anyString());
    }

    @Test
    void onlyAdminMayDisableAnotherUserAndRevokeTheirSessions() {
        var user = new User(11L, null, "", "测试", "", email, "USER", 1, null);
        UserContext.set(new CurrentUser(12L, "USER", null, "s"));
        assertThrows(BusinessException.class, () -> auth.changeStatus(11L, false));
        verifyNoInteractions(users, sessions);
        when(users.lockById(11L)).thenReturn(Optional.of(user));
        UserContext.set(new CurrentUser(12L, "ADMIN", null, "s"));
        auth.changeStatus(11L, false);
        verify(users).updateStatus(11L, 0);
        verify(sessions).revokeAll(11L);
        auth.changeStatus(11L, true);
        verify(users).updateStatus(11L, 1);
        verifyNoMoreInteractions(sessions);
    }

    @Test
    void unregisteredEmailIsCountedAsPasswordFailure() {
        var login = new LoginCommand(email, null, password, null);
        assertEquals(ResultCode.PASSWORD_ERROR.getCode(),
                assertThrows(BusinessException.class, () -> auth.login(login)).getCode());
        verify(sessions).incrementFailure(email);
        verify(sessions, never()).saveSession(anyLong(), anyString(), any());
    }

    @Test
    void captchaExpiresInOneMinuteAndIsSingleUse() {
        when(generator.randomCode(4)).thenReturn("1234");
        when(generator.renderBase64("1234")).thenReturn("image");
        var result = auth.issueCaptcha();
        String id = result.captchaId();
        assertEquals("image", result.imageBase64());
        verify(captcha).save(id, "1234", Duration.ofSeconds(60));
        assertFalse(auth.verifyCaptcha(null, "1234"));
        assertFalse(auth.verifyCaptcha(" ", "1234"));
        assertFalse(auth.verifyCaptcha(id, null));
        assertFalse(auth.verifyCaptcha(id, " "));
        when(captcha.verifyAndRemove(id, "1234")).thenReturn(true, false);
        assertTrue(auth.verifyCaptcha(id, "1234"));
        assertFalse(auth.verifyCaptcha(id, "1234"));
        verify(captcha, times(2)).verifyAndRemove(any(), any());
    }

    @Test
    void invalidAccountsAndClosedChannelsDoNotConsumeLoginAttempts() {
        for (String account : List.of("", "139", "bad@", "a".repeat(101) + "@x.test")) {
            var login = new LoginCommand(account, null, password, null);
            assertEquals(ResultCode.PARAM_INVALID.getCode(),
                    assertThrows(BusinessException.class, () -> auth.login(login)).getCode());
        }
        var channel = new LoginCommand(email, null, password, "offline");
        assertEquals(ResultCode.FORBIDDEN.getCode(),
                assertThrows(BusinessException.class, () -> auth.login(channel)).getCode());
        verifyNoInteractions(sessions, users);
    }

    @Test
    void duplicateMobileNeedsValidCaptchaAndRejectedChangeKeepsSessions() {
        String mobile = "13900000002";
        when(captcha.verifyAndRemove("id", "code")).thenReturn(true);
        when(users.existsByMobile(mobile)).thenReturn(true);
        var duplicate = new RegisterCommand(mobile, null, password, null, "id", "code");
        assertEquals(ResultCode.CONFLICT.getCode(),
                assertThrows(BusinessException.class, () -> auth.register(duplicate)).getCode());
        var user = auth.register(new RegisterCommand(null, email, password, "测试", null, null));
        assertEquals("测试", user.nickName());
        when(users.lockById(user.id())).thenReturn(Optional.of(user));
        UserContext.set(new CurrentUser(user.id(), "USER", null, null));
        assertThrows(BusinessException.class, auth::logout);
        assertThrows(BusinessException.class, () -> auth.changePassword(password, "weak"));
        verify(users, never()).updatePassword(anyLong(), anyString());
        verifyNoInteractions(sessions);
    }
}
