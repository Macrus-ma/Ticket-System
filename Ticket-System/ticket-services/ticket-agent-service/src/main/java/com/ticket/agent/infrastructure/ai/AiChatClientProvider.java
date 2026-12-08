package com.ticket.agent.infrastructure.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * ChatClient 持有者。Spring AI 的 ChatClient.Builder 由自动配置提供，
 * 这里用 ObjectProvider 懒获取并在异常时降级为 null，保证没有可用模型时服务仍能启动。
 */
@Component
public class AiChatClientProvider {

    private static final Logger log = LoggerFactory.getLogger(AiChatClientProvider.class);

    private final ChatClient chatClient;

    public AiChatClientProvider(ObjectProvider<ChatClient.Builder> builderProvider) {
        ChatClient built = null;
        try {
            ChatClient.Builder builder = builderProvider.getIfAvailable();
            if (builder != null) {
                built = builder.build();
            }
        } catch (RuntimeException e) {
            log.warn("ChatClient 初始化失败，AI 能力降级为关键词检索", e);
        }
        this.chatClient = built;
    }

    public ChatClient getOrNull() {
        return chatClient;
    }
}
