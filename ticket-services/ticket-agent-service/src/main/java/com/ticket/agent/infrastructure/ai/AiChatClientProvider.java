package com.ticket.agent.infrastructure.ai;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 默认 ChatClient 适配器。
 * <p>保留这个轻量入口给结构化输出等「不需要切换模型」的用例，实际解析与构建都交给 {@link AiModelRegistry}。</p>
 */
@Component
public class AiChatClientProvider {

    private final AiModelRegistry modelRegistry;

    public AiChatClientProvider(AiModelRegistry modelRegistry) {
        this.modelRegistry = modelRegistry;
    }

    /** 默认模型的 ChatClient；没有任何可用模型时返回空 Optional，由调用方走降级 */
    public Optional<ChatClient> client() {
        return modelRegistry.defaultClient();
    }
}
