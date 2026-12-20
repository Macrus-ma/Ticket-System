package com.ticket.agent.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RuleAnswerCachePolicyTest {

    @Test
    @DisplayName("存在历史或发生查询改写时跳过规则答案缓存，避免不同上下文命中同一答案")
    void skipsCacheWhenHistoryOrRewriteExists() {
        ChatMessage historyMessage = new ChatMessage(1L, "chat-a", "user", "查改签规则", 0, null);
        ChatMessage anotherHistory = new ChatMessage(1L, "chat-b", "user", "查退票规则", 0, null);

        assertThat(RuleAnswerCachePolicy.isEligible(List.of(historyMessage), "那手续费呢", "改签手续费")).isFalse();
        assertThat(RuleAnswerCachePolicy.isEligible(List.of(anotherHistory), "那手续费呢", "退票手续费")).isFalse();
        assertThat(RuleAnswerCachePolicy.isEligible(List.of(), "那手续费呢", "改签手续费")).isFalse();
        assertThat(RuleAnswerCachePolicy.isEligible(List.of(), "退票手续费怎么算", "退票手续费怎么算")).isTrue();

        AnswerCacheService cache = new AnswerCacheService(new InMemoryAgentKvStore(), new AgentAiProperties(),
                new ObjectMapper());
        assertThat(cache.key("改签手续费", "model", "v1"))
                .isNotEqualTo(cache.key("退票手续费", "model", "v1"));
    }
}
