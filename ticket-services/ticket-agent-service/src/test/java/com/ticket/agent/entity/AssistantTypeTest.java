package com.ticket.agent.entity;

import com.ticket.agent.enums.AssistantType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssistantTypeTest {

    @Test
    @DisplayName("AGENT 出现在枚举中且缺省 type 仍兼容为 ASSISTANT")
    void agentTypeAndDefaultCompatibility() {
        assertThat(AssistantType.fromCode("agent")).isEqualTo(AssistantType.AGENT);
        assertThat(AssistantType.AGENT.getCode()).isEqualTo("agent");
        assertThat(AssistantType.fromCode(null)).isEqualTo(AssistantType.ASSISTANT);
        assertThat(AssistantType.fromCode("assistant")).isEqualTo(AssistantType.ASSISTANT);
        assertThat(AssistantType.fromCode("rule")).isEqualTo(AssistantType.RULE);
        assertThat(AssistantType.fromCode("ops")).isEqualTo(AssistantType.OPS);
        assertThatThrownBy(() -> AssistantType.fromCode("unknown")).
                hasMessageContaining("agent");
    }
}
