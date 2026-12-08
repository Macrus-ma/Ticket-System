package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 判断模型是否真正可用。API Key 为空或为占位值 dummy 时，聊天接口必须返回
 * AI_MODEL_NOT_CONFIGURED 的中文提示，而不是发起必然失败的远程调用。
 */
@Component
public class AiModelStatus {

    private static final String NOT_CONFIGURED_MESSAGE = "AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。";

    private final AiChatClientProvider chatClientProvider;

    private final AgentAiProperties properties;

    private final boolean apiKeyPresent;

    private final String modelName;

    public AiModelStatus(AiChatClientProvider chatClientProvider,
                         AgentAiProperties properties,
                         @Value("${spring.ai.openai.api-key:}") String apiKey,
                         @Value("${spring.ai.openai.chat.options.model:deepseek-chat}") String modelName) {
        this.chatClientProvider = chatClientProvider;
        this.properties = properties;
        this.apiKeyPresent = StringUtils.hasText(apiKey) && !"dummy".equalsIgnoreCase(apiKey.trim());
        this.modelName = modelName;
    }

    public boolean isAvailable() {
        return properties.isEnabled() && apiKeyPresent && chatClientProvider.getOrNull() != null;
    }

    public String getModelName() {
        return modelName;
    }

    public String getNotConfiguredMessage() {
        return NOT_CONFIGURED_MESSAGE;
    }
}
