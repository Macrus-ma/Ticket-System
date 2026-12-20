package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import lombok.RequiredArgsConstructor;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多模型注册表。
 * <p>
 * 每个 {@code ticket.ai.models} 条目都会按需构建一个独立的 ChatClient（OpenAI 兼容协议），
 * 聊天请求用 {@code model} 字段指定 id 即可切换；没有配置 Key 或构建失败的模型不参与选择，
 * 调用方拿不到可用模型时走原有的「未配置」降级路径。
 * </p>
 */
@Component
@RequiredArgsConstructor
public class AiModelRegistry {

    private static final Logger log = LoggerFactory.getLogger(AiModelRegistry.class);

    private static final String PLACEHOLDER_KEY = "dummy";

    private final AgentAiProperties properties;

    private final ToolCallingManager toolCallingManager;

    private final AiToolRoundAdvisor aiToolRoundAdvisor;

    private final Map<String, ChatClient> clients = new ConcurrentHashMap<>();

    /** 可切换的模型清单（含不可用项，便于前端提示） */
    public List<ModelInfo> list() {
        List<ModelInfo> result = new ArrayList<>();
        for (AgentAiProperties.ModelSpec spec : properties.getModels()) {
            String id = spec.idOrModel();
            result.add(new ModelInfo(id, spec.getModel(), id.equals(defaultModelId()), isConfigured(spec)));
        }
        return result;
    }

    public String defaultModelId() {
        String configured = properties.getDefaultModel();
        if (StringUtils.hasText(configured)) {
            return configured.trim();
        }
        return properties.getModels().stream().
                map(AgentAiProperties.ModelSpec::idOrModel).
                filter(StringUtils::hasText).
                findFirst().
                orElse("unknown");
    }

    public boolean hasAvailableModel() {
        return properties.isEnabled() && properties.getModels().stream().anyMatch(this::isConfigured);
    }

    /**
     * 解析本次请求使用的模型 id：请求指定的可用模型优先，其次默认模型，最后任意可用模型。
     *
     * @return 模型 id；没有任何可用模型时返回空 Optional，由调用方走「未配置」降级
     */
    public Optional<String> resolve(String requestedModel) {
        Map<String, AgentAiProperties.ModelSpec> configured = configuredModels();
        if (configured.isEmpty()) {
            return Optional.empty();
        }
        if (StringUtils.hasText(requestedModel)) {
            String requested = requestedModel.trim();
            if (configured.containsKey(requested)) {
                return Optional.of(requested);
            }
            log.warn("请求的模型不可用，回退默认模型 requested={} default={}", requested, defaultModelId());
        }
        String defaultId = defaultModelId();
        if (configured.containsKey(defaultId)) {
            return Optional.of(defaultId);
        }
        return configured.keySet().stream().findFirst();
    }

    /**
     * 按任务路由解析模型：用户显式请求优先；否则任务配置模型可用时使用；最后回退现有 default-model。
     */
    public Optional<String> resolveForTask(String task, String requestedModel) {
        if (StringUtils.hasText(requestedModel)) {
            return resolve(requestedModel);
        }
        AgentAiProperties.TaskRoutingSpec spec = taskSpec(task);
        if (spec != null && StringUtils.hasText(spec.getModel())) {
            String model = spec.getModel().trim();
            if (configuredModels().containsKey(model)) {
                return Optional.of(model);
            }
        }
        return resolve(null);
    }

    /**
     * 获取指定模型的 ChatClient。模型未配置、构建失败时返回空 Optional，
     * 调用方统一走降级路径，而不是在业务里判 null。
     */
    public Optional<ChatClient> client(String modelId) {
        if (!StringUtils.hasText(modelId)) {
            return Optional.empty();
        }
        ChatClient cached = clients.get(modelId);
        if (cached != null) {
            return Optional.of(cached);
        }
        AgentAiProperties.ModelSpec spec = configuredModels().get(modelId);
        if (spec == null) {
            return Optional.empty();
        }
        try {
            ChatClient built = build(spec);
            clients.put(modelId, built);
            return Optional.of(built);
        } catch (RuntimeException e) {
            // 构建失败（端点参数异常等）与「未配置」同等待遇：不向聊天链路抛异常，由调用方走降级
            log.warn("构建 ChatClient 失败 model={}", modelId, e);
            return Optional.empty();
        }
    }

    public Optional<ChatClient> defaultClient() {
        return resolve(null).flatMap(this::client);
    }

    /**
     * 故障切换候选顺序：本次请求解析出的模型优先，其余可用模型按配置顺序跟随。
     * 只返回已配置（有 key/baseUrl/model）的模型；熔断状态由调用方逐个判断。
     */
    public List<String> fallbackCandidates(String preferredModelId) {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        if (StringUtils.hasText(preferredModelId)) {
            ids.add(preferredModelId.trim());
        }
        ids.addAll(configuredModels().keySet());
        return List.copyOf(ids);
    }

    /**
     * 任务级 fallback 顺序：当前模型优先，其次任务配置的 fallback（只取已配置 Key 的模型），最后其余可用模型。
     */
    public List<String> fallbackCandidates(String preferredModelId, String task) {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        if (StringUtils.hasText(preferredModelId)) {
            ids.add(preferredModelId.trim());
        }
        AgentAiProperties.TaskRoutingSpec spec = taskSpec(task);
        if (spec != null && spec.getFallbacks() != null) {
            for (String fallback : spec.getFallbacks()) {
                if (StringUtils.hasText(fallback) && configuredModels().containsKey(fallback.trim())) {
                    ids.add(fallback.trim());
                }
            }
        }
        ids.addAll(configuredModels().keySet());
        return List.copyOf(ids);
    }

    private AgentAiProperties.TaskRoutingSpec taskSpec(String task) {
        if (!StringUtils.hasText(task) || properties.getTaskRouting() == null) {
            return null;
        }
        return properties.getTaskRouting().get(task.trim());
    }

    private ChatClient build(AgentAiProperties.ModelSpec spec) {
        // Spring AI 2.x：端点与 Key 放在 ChatOptions 上，模型 Builder 会据此创建独立的客户端
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder().
                model(spec.getModel()).
                baseUrl(spec.getBaseUrl()).
                apiKey(spec.getApiKey().trim());
        if (spec.getTemperature() != null) {
            options.temperature(spec.getTemperature());
        }
        if (spec.getMaxTokens() != null) {
            options.maxTokens(spec.getMaxTokens());
        }
        // Spring AI 2.x 起，ChatModel 内置的工具执行已废弃（forRemoval），
        // 工具统一由 ChatClient 侧的 ToolCallingAdvisor 执行；
        // ChatClient.builder(...) 会自动注册该 Advisor，因此这里不再向 ChatModel 传 ToolCallingManager。
        OpenAiChatModel chatModel = OpenAiChatModel.builder().
                options(options.build()).
                build();
        // 显式注入自定义 ToolCallingManager（含确认元数据策略与轨迹装饰），再叠加轮次顾问。
        // 轮次顾问的 order 略大于 ToolCallingAdvisor，保证它位于工具循环内层、每次模型调用都能被计数与裁剪工具。
        return ChatClient.builder(chatModel, ObservationRegistry.NOOP, null, null,
                        ToolCallingAdvisor.builder().toolCallingManager(toolCallingManager)).
                defaultAdvisors(aiToolRoundAdvisor).
                build();
    }

    private Map<String, AgentAiProperties.ModelSpec> configuredModels() {
        Map<String, AgentAiProperties.ModelSpec> result = new LinkedHashMap<>();
        for (AgentAiProperties.ModelSpec spec : properties.getModels()) {
            String id = spec.idOrModel();
            if (StringUtils.hasText(id) && isConfigured(spec)) {
                result.put(id, spec);
            }
        }
        return result;
    }

    private boolean isConfigured(AgentAiProperties.ModelSpec spec) {
        String key = spec.getApiKey();
        return StringUtils.hasText(key)
                && !PLACEHOLDER_KEY.equalsIgnoreCase(key.trim())
                && StringUtils.hasText(spec.getBaseUrl())
                && StringUtils.hasText(spec.getModel());
    }

    /** 模型清单项 */
    public record ModelInfo(String id, String model, boolean defaultModel, boolean available) {
    }
}
