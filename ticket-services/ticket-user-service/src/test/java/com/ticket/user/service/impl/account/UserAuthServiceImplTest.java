package com.ticket.user.service.impl.account;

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
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserAuthServiceImplTest {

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
                passwords, tokens, properties, mock(CaptchaGenerator.class));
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
}
