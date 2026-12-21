package com.ticket.user.cache.account;

import com.ticket.common.core.exception.ServiceUnavailableException;
import com.ticket.common.security.jwt.LoginSessions;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RedisLoginSessionRepositoryTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RedisLoginSessionRepository repository = new RedisLoginSessionRepository(redis);

    @Test
    void creationSharesGatewayKeysAndRevocationScopesDiffer() {
        String version = LoginSessions.generationKey(12L);
        String session = LoginSessions.sessionKey(12L, "browser");
        repository.saveSession(12L, "browser", Duration.ofMinutes(10));
        verify(redis).execute(any(RedisScript.class), eq(List.of(version, session)), anyString(), eq("600000"));
        repository.deleteSession(12L, "browser");
        verify(redis).delete(session);
        verify(redis, never()).delete(version);
        repository.revokeAll(12L);
        verify(redis).delete(version);
    }

    @Test
    void invalidFailureCounterIsClearedAndOutageIsReported() {
        String account = "test@example.test";
        String key = "ticket:user:login:fail:" + account;
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(key)).thenReturn(null, "4", "invalid").
                thenThrow(new DataAccessResourceFailureException("offline"));
        assertEquals(0, repository.getFailureCount(account));
        assertEquals(4, repository.getFailureCount(account));
        assertEquals(0, repository.getFailureCount(account));
        verify(redis).delete(key);
        assertThrows(ServiceUnavailableException.class, () -> repository.getFailureCount(account));
    }

    @Test
    void failureCounterUsesFifteenMinuteWindowAndPerAccountReset() {
        var key = "ticket:user:login:fail:buyer@example.test";
        when(redis.execute(any(RedisScript.class), eq(List.of(key)), eq("900000"))).thenReturn(3L);
        assertEquals(3, repository.incrementFailure("buyer@example.test"));
        repository.clearFailure("buyer@example.test");
        verify(redis).delete(key);
    }
}
