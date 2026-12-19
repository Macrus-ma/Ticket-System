package com.ticket.agent.application.confirmation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfirmationStoreTest {

    @Test
    @DisplayName("确认单 JSON 往返保持摘要与 PII 映射，take 只能消费一次")
    void savesFindsAndTakesOnce() {
        InMemoryAgentKvStore kv = new InMemoryAgentKvStore();
        ConfirmationStore store = new ConfirmationStore(kv, new AgentAiProperties(), new ObjectMapper());
        ConfirmationRecord record = record("conf_1");

        store.save(record);
        ConfirmationRecord found = store.find("conf_1").orElseThrow();
        assertThat(found.confirmationId()).isEqualTo("conf_1");
        assertThat(found.items()).hasSize(1);
        assertThat(found.items().getFirst().totalAmount()).isEqualByComparingTo("200.00");
        assertThat(found.piiMapping()).containsEntry("__PII_PHONE_1__", "13800138000");
        assertThat(found.assistantToolCalls().getFirst().arguments()).contains("102");

        ConfirmationRecord taken = store.take("conf_1").orElseThrow();
        assertThat(taken.confirmationId()).isEqualTo("conf_1");
        assertThat(store.take("conf_1")).isEmpty();
        assertThat(store.find("conf_1")).isEmpty();
    }

    @Test
    @DisplayName("确认单存储不可用时明确抛出异常，由写操作链路 fail-closed")
    void throwsWhenStoreUnavailable() {
        InMemoryAgentKvStore kv = new InMemoryAgentKvStore();
        kv.setAvailable(false);
        ConfirmationStore store = new ConfirmationStore(kv, new AgentAiProperties(), new ObjectMapper());
        assertThatThrownBy(() -> store.save(record("conf_2")))
                .isInstanceOf(ConfirmationUnavailableException.class);
    }

    private static ConfirmationRecord record(String id) {
        return new ConfirmationRecord(id, 9L, "chat-1", "trace-1", "assistant", "deepseek-chat",
                "system prompt", List.of(new ConfirmationMessage("user", "帮我下单")), "帮我买一张",
                "", List.of(new ConfirmationToolCall("call-1", "function", "createOrder",
                "{\"programId\":7,\"categoryId\":102,\"quantity\":2}")),
                List.of(new ConfirmationItem("call-1", "call-1", "createOrder",
                        "{\"programId\":7,\"categoryId\":102,\"quantity\":2}", "周杰伦演唱会", "普通票",
                        2, List.of("张三", "李四"), new BigDecimal("100.00"), new BigDecimal("200.00"), null)),
                Map.of("__PII_PHONE_1__", "13800138000"), 1, System.currentTimeMillis(),
                System.currentTimeMillis() + 300_000);
    }
}
