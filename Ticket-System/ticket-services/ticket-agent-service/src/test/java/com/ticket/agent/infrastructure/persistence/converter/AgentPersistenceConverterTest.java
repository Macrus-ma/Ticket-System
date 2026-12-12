package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.infrastructure.persistence.po.AiTracePO;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AgentPersistenceConverterTest {

    @Test
    void restoresDefaultsForOlderTraceRows() {
        AiTracePO row = new AiTracePO();
        row.setTraceId("trace-1");

        var trace = Mappers.getMapper(AiTraceConverter.class).toDomain(row);

        assertEquals("trace-1", trace.traceId());
        assertEquals(BigDecimal.ZERO, trace.estimatedCost());
        assertEquals(0, trace.totalTokens());
        assertEquals(0, trace.latencyMs());
        assertEquals("", trace.errorMessage());
    }

    @Test
    void storesMissingTokenCountAsZeroAndDelegatesAuditFields() {
        var converter = Mappers.getMapper(ChatMessageConverter.class);
        var message = new ChatMessage(1L, "chat-1", "user", "你好", null, null);

        var row = converter.toPO(message);

        assertEquals(0, row.getTokenCount());
        assertEquals(message.content(), converter.toDomain(row).content());
        assertNull(row.getCreateTime());
    }
}
