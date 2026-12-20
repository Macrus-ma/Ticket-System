package com.ticket.agent.application;

import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.domain.repository.ChatMessageRepository;
import com.ticket.agent.infrastructure.config.AgentMemoryProperties;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SessionSummaryServiceTest {

    @Test
    @DisplayName("会话摘要只保留最近用户/助手文本且超过长度截断")
    void summarizesRecentMessagesAndTruncates() {
        AgentMemoryProperties properties = new AgentMemoryProperties();
        properties.setSummaryMaxChars(20);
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
                return List.of(new ChatMessage(1L, chatId, "user", "我周末想看话剧", 0, null),
                        new ChatMessage(2L, chatId, "assistant", "推荐您查看测试演出", 0, null));
            }
        };
        InMemoryAgentKvStore store = new InMemoryAgentKvStore();
        SessionSummaryService service = new SessionSummaryService(store, repository, properties);

        service.refresh("chat-1");

        String summary = service.find("chat-1").orElseThrow();
        assertThat(summary).startsWith("用户：我周末想看话剧");
        assertThat(summary.length()).isLessThanOrEqualTo(21);
    }
}
