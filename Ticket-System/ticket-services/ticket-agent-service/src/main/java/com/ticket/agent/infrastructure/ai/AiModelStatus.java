package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.springframework.stereotype.Component;

/**
 * 判断模型是否真正可用：没有配置任何带 Key 的模型（或 AI_ENABLED=false）时，
 * 聊天接口必须返回 AI_MODEL_NOT_CONFIGURED 的中文提示，而不是发起必然失败的远程调用。
 */
@Component
public class AiModelStatus {

    private static final String NOT_CONFIGURED_MESSAGE = "AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。";

    private final AiModelRegistry modelRegistry;

    private final AgentAiProperties properties;

    public AiModelStatus(AiModelRegistry modelRegistry, AgentAiProperties properties) {
        this.modelRegistry = modelRegistry;
        this.properties = properties;
    }

    public boolean isAvailable() {
        return properties.isEnabled() && modelRegistry.hasAvailableModel();
    }

    /** 默认模型 id，用于日志与调用链路 */
    public String getModelName() {
        return modelRegistry.defaultModelId();
    }

    public String getNotConfiguredMessage() {
        return NOT_CONFIGURED_MESSAGE;
    }
}
