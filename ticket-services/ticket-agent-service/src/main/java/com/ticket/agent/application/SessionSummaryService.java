package com.ticket.agent.application;

import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.application.cache.AgentKvStoreException;
import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.domain.repository.ChatMessageRepository;
import com.ticket.agent.infrastructure.config.AgentMemoryProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 会话摘要：只做确定性截取（最近若干条 user/assistant 文本），不额外消耗模型 token、不做用户画像推断。
 * 按 chatId 整键存入 KV，默认 24 小时过期；读取失败按无摘要处理，不阻断对话。
 */
@Service
public class SessionSummaryService {

    private static final Logger log = LoggerFactory.getLogger(SessionSummaryService.class);

    private static final String KEY_PREFIX = "ticket:agent:summary:";

    private final AgentKvStore kvStore;

    private final ChatMessageRepository chatMessageRepository;

    private final AgentMemoryProperties properties;

    public SessionSummaryService(AgentKvStore kvStore, ChatMessageRepository chatMessageRepository,
                                 AgentMemoryProperties properties) {
        this.kvStore = kvStore;
        this.chatMessageRepository = chatMessageRepository;
        this.properties = properties;
    }

    public Optional<String> find(String chatId) {
        if (chatId == null || chatId.isBlank()) {
            return Optional.empty();
        }
        try {
            return kvStore.get(key(chatId)).filter(text -> !text.isBlank());
        } catch (AgentKvStoreException e) {
            log.warn("读取会话摘要失败，按无摘要处理 chatId={}", chatId, e);
            return Optional.empty();
        }
    }

    public void refresh(String chatId) {
        if (chatId == null || chatId.isBlank()) {
            return;
        }
        try {
            List<ChatMessage> messages = chatMessageRepository.listRecent(chatId,
                    Math.max(1, properties.getSummaryRecentMessages()));
            String summary = summarize(messages);
            if (summary.isBlank()) {
                return;
            }
            kvStore.set(key(chatId), summary, Duration.ofHours(Math.max(1L, properties.getSummaryTtlHours())));
        } catch (RuntimeException e) {
            log.warn("刷新会话摘要失败，不影响当前回答 chatId={}", chatId, e);
        }
    }

    String summarize(List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }
        StringBuilder summary = new StringBuilder();
        for (ChatMessage message : messages) {
            if (message == null || !("user".equals(message.role()) || "assistant".equals(message.role()))) {
                continue;
            }
            String content = message.content() == null ? "" : message.content().replaceAll("\\s+", " ").trim();
            if (content.isEmpty()) {
                continue;
            }
            String prefix = "user".equals(message.role()) ? "用户：" : "助手：";
            if (summary.length() + prefix.length() + content.length() > properties.getSummaryMaxChars()) {
                int remaining = Math.max(0, properties.getSummaryMaxChars() - summary.length() - prefix.length());
                if (remaining > 0) {
                    summary.append(prefix).append(content, 0, Math.min(content.length(), remaining)).append("…");
                }
                break;
            }
            summary.append(prefix).append(content).append("\n");
        }
        return summary.toString().trim();
    }

    private String key(String chatId) {
        return KEY_PREFIX + chatId;
    }
}
