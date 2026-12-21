package com.ticket.agent.service.impl;

import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.exception.OrderIdempotencyUnavailableException;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderIdempotencyServiceTest {

    @Test
    @DisplayName("同会话同参数复用幂等键，newOrder 轮换，显式释放后可重新生成")
    void reusesAndRotatesToken() {
        InMemoryAgentKvStore store = new InMemoryAgentKvStore();
        OrderIdempotencyService service = new OrderIdempotencyService(store, new AgentAiProperties());
        String fingerprint = service.fingerprint(7L, 102L, List.of(2L, 1L));

        OrderIdempotencyService.ResolvedToken first = service.resolve(9L, "chat-1", fingerprint, false);
        OrderIdempotencyService.ResolvedToken again = service.resolve(9L, "chat-1",
                service.fingerprint(7L, 102L, List.of(1L, 2L)), false);
        OrderIdempotencyService.ResolvedToken newOrder = service.resolve(9L, "chat-1", fingerprint, true);
        OrderIdempotencyService.ResolvedToken afterRotation = service.resolve(9L, "chat-1", fingerprint, false);
        OrderIdempotencyService.ResolvedToken otherChat = service.resolve(9L, "chat-2", fingerprint, false);

        assertThat(first.reused()).isFalse();
        assertThat(again.token()).isEqualTo(first.token());
        assertThat(again.reused()).isTrue();
        assertThat(newOrder.token()).isNotEqualTo(first.token());
        assertThat(afterRotation.token()).isEqualTo(newOrder.token());
        assertThat(otherChat.token()).isNotEqualTo(first.token());
        assertThat(first.token()).hasSizeLessThanOrEqualTo(64);

        service.clear(9L, "chat-1", fingerprint);
        OrderIdempotencyService.ResolvedToken afterClear = service.resolve(9L, "chat-1", fingerprint, false);
        assertThat(afterClear.token()).isNotEqualTo(afterRotation.token());
    }

    @Test
    @DisplayName("Redis 故障时普通下单退化为确定性哈希，newOrder 明确拒绝")
    void fallsBackToDeterministicTokenWhenStoreFails() {
        InMemoryAgentKvStore store = new InMemoryAgentKvStore();
        store.setAvailable(false);
        OrderIdempotencyService service = new OrderIdempotencyService(store, new AgentAiProperties());
        String fingerprint = service.fingerprint(7L, 102L, List.of(1L));

        OrderIdempotencyService.ResolvedToken first = service.resolve(9L, "chat-1", fingerprint, false);
        OrderIdempotencyService.ResolvedToken second = service.resolve(9L, "chat-1", fingerprint, false);
        OrderIdempotencyService.ResolvedToken other = service.resolve(9L, "chat-2", fingerprint, false);

        assertThat(first.token()).startsWith("ai-").hasSizeLessThanOrEqualTo(64);
        assertThat(second.token()).isEqualTo(first.token());
        assertThat(other.token()).isNotEqualTo(first.token());
        assertThatThrownBy(() -> service.resolve(9L, "chat-1", fingerprint, true)).
                isInstanceOf(OrderIdempotencyUnavailableException.class);
    }
}
