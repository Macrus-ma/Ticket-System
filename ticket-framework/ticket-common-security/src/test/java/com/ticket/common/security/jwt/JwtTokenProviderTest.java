package com.ticket.common.security.jwt;

import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.ForbiddenException;
import com.ticket.common.core.exception.UnauthorizedException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JwtTokenProviderTest {

    @Test
    void sessionIdentityIsScopedToRequest() {
        JwtProperties props = new JwtProperties();
        assertThrows(IllegalStateException.class, () -> new JwtTokenProvider(props));
        props.setSecret(UUID.randomUUID().toString());
        JwtTokenProvider provider = new JwtTokenProvider(props);
        try {
            UserContext.set(provider.parse(provider.createToken(8L, "USER", "session")));
            assertEquals(8L, UserContext.requireUserId());
            assertEquals("session", UserContext.get().sessionId());
            assertThrows(ForbiddenException.class, UserContext::requireAdmin);
            UserContext.set(provider.parse(provider.createToken(9L, "ADMIN")));
            UserContext.requireAdmin();
            assertEquals(9L, UserContext.requireUserId());
        } finally {
            UserContext.clear();
        }
        assertThrows(UnauthorizedException.class, UserContext::requireUserId);
        props.setExpireMinutes(-1);
        String expired = provider.createToken(8L, "USER");
        assertThrows(UnauthorizedException.class, () -> provider.parse(expired));
    }
}
