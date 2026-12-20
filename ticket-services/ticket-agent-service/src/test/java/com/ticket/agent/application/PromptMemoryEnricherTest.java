package com.ticket.agent.application;

import com.ticket.agent.application.pii.PiiMaskingContext;
import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.repository.ChatMessageRepository;
import com.ticket.agent.infrastructure.config.AgentMemoryProperties;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PromptMemoryEnricherTest {

    @Test
    @DisplayName("偏好与会话摘要注入 system prompt 前必须共享 PII 脱敏占位符")
    void masksPreferencesAndSummaryBeforeModelPrompt() {
        PiiMaskingContext pii = new PiiMaskingContext();
        String phone = "13800138000";

        String prompt = PromptMemoryEnricher.enrich(AssistantType.AGENT, "基础系统提示",
                List.of("联系我 " + phone), "用户：我的手机号是 " + phone, pii);

        assertThat(prompt).contains("__PII_PHONE_1__");
        assertThat(prompt).doesNotContain(phone);
        assertThat(pii.mask(phone)).isEqualTo("__PII_PHONE_1__");
    }

    @Test
    @DisplayName("规则助手仍保持纯规则 prompt，不注入记忆")
    void rulePromptUnchanged() {
        assertThat(PromptMemoryEnricher.enrich(AssistantType.RULE, "规则提示",
                List.of("偏好"), "摘要", new PiiMaskingContext())).isEqualTo("规则提示");
    }

    @Test
    @DisplayName("上一轮含手机号的会话摘要下一轮注入 system prompt 时使用 PII 占位符")
    void masksPreviousTurnSummaryPhone() {
        InMemoryAgentKvStore kvStore = new InMemoryAgentKvStore();
        ChatMessageRepository repository = new ChatMessageRepository() {
            @Override
            public void save(ChatMessage message) {
            }

            @Override
            public List<ChatMessage> listByChatId(String chatId) {
                return List.of();
            }

            @Override
            public List<ChatMessage> listRecent(String chatId, int limit) {
                return List.of(new ChatMessage(1L, chatId, "user", "我的手机号是 13800138000", 0, null));
            }
        };
        SessionSummaryService summaryService = new SessionSummaryService(kvStore, repository,
                new AgentMemoryProperties());
        summaryService.refresh("chat-1");

        PiiMaskingContext pii = new PiiMaskingContext();
        String prompt = PromptMemoryEnricher.enrich(AssistantType.AGENT, "基础系统提示", List.of(),
                summaryService.find("chat-1").orElseThrow(), pii);

        assertThat(prompt).contains("__PII_PHONE_1__");
        assertThat(prompt).doesNotContain("13800138000");
    }
}
