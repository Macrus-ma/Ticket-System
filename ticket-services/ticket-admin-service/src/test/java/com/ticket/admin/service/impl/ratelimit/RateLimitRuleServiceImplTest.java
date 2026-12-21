package com.ticket.admin.service.impl.ratelimit;

import com.ticket.admin.cache.ratelimit.RateLimitRuleRedisPublisher;
import com.ticket.admin.dto.command.ratelimit.RateLimitRuleCommand;
import com.ticket.admin.repository.ratelimit.RateLimitRuleRepository;
import com.ticket.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RateLimitRuleServiceImplTest {

    private final RateLimitRuleRepository repository = mock(RateLimitRuleRepository.class);
    private final RateLimitRuleRedisPublisher publisher = mock(RateLimitRuleRedisPublisher.class);
    private final RateLimitRuleServiceImpl rules = new RateLimitRuleServiceImpl(repository, publisher);

    @Test
    void onlyPublishAfterNormalizedWrite() {
        var command = new RateLimitRuleCommand(" test ", List.of("/orders", " /orders "), "user", 3, 5L, null, null);
        Long id = rules.create(command);
        var order = inOrder(repository, publisher);
        order.verify(repository).insert(argThat(rule -> id.equals(rule.id()) && rule.enabled()
                && rule.paths().equals(List.of("/orders")) && "USER".equals(rule.dimension())));
        order.verify(publisher).rebuildAll();
        doThrow(new DuplicateKeyException("duplicate")).when(repository).insert(any());
        assertThrows(BusinessException.class, () -> rules.create(command));
        verify(publisher, times(1)).rebuildAll();
    }

    @Test
    void invalidRulesDoNotChangeState() {
        for (var command : List.of(
                new RateLimitRuleCommand("test", List.of("relative"), "IP", 3, 5L, 1, true),
                new RateLimitRuleCommand("test", List.of("/orders"), "unknown", 3, 5L, 1, true))) {
            assertThrows(BusinessException.class, () -> rules.create(command));
        }
        verifyNoInteractions(repository, publisher);
    }
}
