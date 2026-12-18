package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.infrastructure.persistence.po.AiTracePO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class AgentPersistenceConverterTest {

    @Test
    @DisplayName("旧追踪记录恢复默认字段")
    void restoresDefaultsForOlderTraceRows() {
        AiTracePO row = new AiTracePO();
        row.setTraceId("trace-1");

        var trace = Mappers.getMapper(AiTraceConverter.class).toDomain(row);

        assertThat(trace.traceId()).isEqualTo("trace-1");
        assertThat(trace.estimatedCost()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(trace.totalTokens()).isZero();
        assertThat(trace.latencyMs()).isZero();
        assertThat(trace.errorMessage()).isEmpty();
    }

    @Test
    @DisplayName("缺失 token 数按零存储并保留审计字段填充")
    void storesMissingTokenCountAsZeroAndDelegatesAuditFields() {
        var converter = Mappers.getMapper(ChatMessageConverter.class);
        var message = new ChatMessage(1L, "chat-1", "user", "你好", null, null);

        var row = converter.toPO(message);

        assertThat(row.getTokenCount()).isZero();
        assertThat(converter.toDomain(row).content()).isEqualTo(message.content());
        assertThat(row.getCreateTime()).isNull();
    }
}
