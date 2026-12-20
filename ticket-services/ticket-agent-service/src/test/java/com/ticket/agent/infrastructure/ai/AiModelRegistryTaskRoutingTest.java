package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.application.AiRoundRecorder;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.model.tool.DefaultToolCallingManager;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AiModelRegistryTaskRoutingTest {

    @Test
    @DisplayName("任务路由未配置或显式模型优先，任务 fallback 只保留已配置 Key 的模型")
    void routesTaskAndFallbackWithConfiguredModels() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.setDefaultModel("deepseek-chat");
        properties.setModels(List.of(
                model("deepseek-chat", "key-a"),
                model("cheap-model", "key-b"),
                model("unconfigured", "")));
        AgentAiProperties.TaskRoutingSpec agent = new AgentAiProperties.TaskRoutingSpec();
        agent.setModel("cheap-model");
        agent.setFallbacks(List.of("unconfigured", "deepseek-chat", "missing"));
        properties.getTaskRouting().put("agent", agent);
        AiModelRegistry registry = new AiModelRegistry(properties,
                DefaultToolCallingManager.builder().build(),
                new AiToolRoundAdvisor(new AiRoundRecorder(null)));

        assertThat(registry.resolveForTask("agent", null)).contains("cheap-model");
        assertThat(registry.resolveForTask("agent", "deepseek-chat")).contains("deepseek-chat");
        assertThat(registry.resolveForTask("rule", null)).contains("deepseek-chat");
        assertThat(registry.fallbackCandidates("cheap-model", "agent"))
                .containsExactly("cheap-model", "deepseek-chat");
        assertThat(registry.resolveForTask("agent", "unconfigured")).contains("deepseek-chat");
    }

    private AgentAiProperties.ModelSpec model(String id, String apiKey) {
        AgentAiProperties.ModelSpec spec = new AgentAiProperties.ModelSpec();
        spec.setId(id);
        spec.setModel(id);
        spec.setBaseUrl("http://localhost:1/v1");
        spec.setApiKey(apiKey);
        return spec;
    }
}
