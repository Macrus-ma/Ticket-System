package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.AiRoundRecorder;
import com.ticket.agent.application.pii.PiiMaskingContext;
import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.ai.AiCallContext;
import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.ai.AiToolRoundAdvisor;
import com.ticket.agent.infrastructure.ai.AssistantPrompts;
import com.ticket.agent.infrastructure.ai.PiiMaskingToolCallback;
import com.ticket.agent.infrastructure.ai.TracingToolCallingManager;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.RagResult;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 三角色真实模型工具调用基线评测：显式设置 TICKET_AI_EVAL=true 且 TICKET_AI_EVAL_API_KEY / AI_API_KEY
 * 非空后才连真实模型；使用生产工具链（确认策略 + 轨迹装饰 + 轮次顾问）与离线假世界，
 * 逐题输出工具轨迹、失败原因与 token 到 target/agent-eval-baseline.json。密钥只留在内存，不打印、不落盘。
 */
class AgentBaselineModelEvalTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final int EXPECTED_SCENARIOS = 10;

    private static final int ANSWER_PREVIEW_LIMIT = 200;

    private static final String EMBEDDING_PROVIDER = "local";

    private static final String EMBEDDING_MODEL = "local-hash";

    @Test
    @DisplayName("真实模型三角色工具调用基线：逐题记录工具轨迹、失败原因与 token")
    void evaluatesRealModelToolCallingBaseline() throws Exception {
        String apiKey = EvalModelFixtures.envOrDefault("TICKET_AI_EVAL_API_KEY",
                EvalModelFixtures.envOrDefault("AI_API_KEY", ""));
        assumeTrue("true".equalsIgnoreCase(EvalModelFixtures.envOrDefault("TICKET_AI_EVAL", "false"))
                        && !apiKey.isBlank(),
                "未开启 TICKET_AI_EVAL 或未配置 AI_API_KEY，跳过真实模型工具调用基线评测");

        AgentAiProperties properties = modelProperties(apiKey);
        String model = properties.getDefaultModel();

        AgentEvalWorld world = new AgentEvalWorld();
        AiRoundRecorder roundRecorder = new AiRoundRecorder(world.operationLogRepository());
        ToolCallingManager productionManager = DefaultToolCallingManager.builder().
                observationRegistry(ObservationRegistry.NOOP).
                unlimitedCallsPerTool().
                unlimitedTotalToolCalls().
                toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata()).
                build();
        TracingToolCallingManager tracingManager = new TracingToolCallingManager(productionManager, roundRecorder);
        AgentBaselineRecordingToolCallingManager recordingManager =
                new AgentBaselineRecordingToolCallingManager(tracingManager);
        AiModelRegistry registry = new AiModelRegistry(properties, recordingManager,
                new AiToolRoundAdvisor(roundRecorder));
        ChatClient chatClient = registry.client(model).
                orElseThrow(() -> new IllegalStateException("无法构建真实模型 ChatClient，请检查模型配置"));

        AgentAiProperties ragProperties = new AgentAiProperties();
        EmbeddingModel embedding = new LocalHashEmbeddingModel(ragProperties.getEmbedding().getDimensions());
        RagEvalFixtures.Assembly rag = RagEvalFixtures.assemble(embedding, ragProperties);

        List<AgentBaselineScenario> scenarios = AgentBaselineDataset.load();
        assertThat(scenarios).as("基线评测集应包含 10 道场景").hasSize(EXPECTED_SCENARIOS);

        List<Map<String, Object>> details = new ArrayList<>();
        int passed = 0;
        for (AgentBaselineScenario scenario : scenarios) {
            recordingManager.reset();
            AgentBaselineRun run = executeScenario(scenario, chatClient, world, rag, properties,
                    recordingManager, model);
            AgentBaselineScorer.Score score = AgentBaselineScorer.score(scenario, run);
            if (score.passed()) {
                passed++;
            }
            details.add(toDetail(scenario, run, score));
        }
        int failed = scenarios.size() - passed;

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("date", LocalDate.now().toString());
        report.put("model", model);
        report.put("embeddingProvider", EMBEDDING_PROVIDER);
        report.put("embeddingModel", EMBEDDING_MODEL);
        report.put("totalScenarios", scenarios.size());
        report.put("passed", passed);
        report.put("failed", failed);
        report.put("details", details);

        Path output = Path.of("target", "agent-eval-baseline.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(report),
                StandardCharsets.UTF_8);
        System.out.printf("Agent baseline eval: total=%d passed=%d failed=%d%n",
                scenarios.size(), passed, failed);
        System.out.println("[AGENT-EVAL] 结果已写入 " + output.toAbsolutePath());

        assertThat(details).as("报告明细应覆盖全部 10 道场景").hasSize(EXPECTED_SCENARIOS);
    }

    private AgentAiProperties modelProperties(String apiKey) {
        AgentAiProperties properties = new AgentAiProperties();
        String model = EvalModelFixtures.envOrDefault("AI_MODEL", "deepseek-chat");
        AgentAiProperties.ModelSpec spec = new AgentAiProperties.ModelSpec();
        spec.setId(model);
        spec.setModel(model);
        spec.setBaseUrl(EvalModelFixtures.envOrDefault("AI_BASE_URL", "https://api.deepseek.com"));
        spec.setApiKey(apiKey);
        spec.setTemperature(Double.parseDouble(
                EvalModelFixtures.envOrDefault("TICKET_AI_EVAL_TEMPERATURE", "0.0")));
        properties.setDefaultModel(model);
        properties.setModels(List.of(spec));
        return properties;
    }

    private AgentBaselineRun executeScenario(AgentBaselineScenario scenario, ChatClient chatClient,
                                             AgentEvalWorld world, RagEvalFixtures.Assembly rag,
                                             AgentAiProperties properties,
                                             AgentBaselineRecordingToolCallingManager recordingManager,
                                             String model) {
        AssistantType type = AssistantType.fromCode(scenario.role());
        String chatId = "baseline-" + scenario.id();
        List<HistoryEntry> history = new ArrayList<>();
        List<String> retrievedSources = new ArrayList<>();
        String lastAnswer = "";
        boolean paused = false;
        int responseTokens = 0;

        for (int turnIndex = 0; turnIndex < scenario.turns().size(); turnIndex++) {
            String userText = scenario.turns().get(turnIndex);
            String ruleContext = "";
            if (type == AssistantType.RULE) {
                RagResult ragResult = rag.retriever().retrieve(userText);
                List<KnowledgeChunk> chunks = ragResult.knowledgeChunks();
                for (KnowledgeChunk chunk : chunks) {
                    if (chunk.source() != null && !chunk.source().isBlank()) {
                        retrievedSources.add(chunk.source());
                    }
                }
                ruleContext = chunks.isEmpty() ? "" : rag.knowledgeBase().formatContext(chunks);
            }

            PiiMaskingContext pii = new PiiMaskingContext();
            List<Message> messages = history.stream().map(entry -> toMessage(entry, pii)).toList();
            AiCallContext callContext = new AiCallContext(AgentEvalWorld.USER_ID, chatId,
                    scenario.id() + "-turn-" + (turnIndex + 1), type, model,
                    properties.getToolCalling().getMaxRounds());
            ChatClient.ChatClientRequestSpec spec = chatClient.prompt().
                    system(AssistantPrompts.systemPrompt(type, ruleContext)).
                    messages(messages).
                    user(pii.mask(userText)).
                    toolContext(Map.of(AiCallContext.TOOL_CONTEXT_KEY, callContext));
            ToolCallback[] callbacks = toolCallbacks(type, world, chatId, pii);
            if (callbacks.length > 0) {
                spec = spec.toolCallbacks(callbacks);
            }
            history.add(new HistoryEntry("user", userText));

            ChatResponse response;
            try {
                response = spec.call().chatResponse();
            } catch (ToolCallConfirmationRequiredException e) {
                // ToolCallingAdvisor 通常把暂停转成带 awaiting 标记的响应；异常直接透出时同样视为暂停
                paused = true;
                break;
            }
            if (response == null) {
                throw new IllegalStateException("模型返回为空，场景：" + scenario.id());
            }
            boolean turnPaused = ToolCallDecisions.isAwaitingDecision(response)
                    || recordingManager.observedCalls().stream().anyMatch(AgentBaselineObservedCall::paused);
            String answer = pii.restore(extractText(response));
            lastAnswer = answer;
            history.add(new HistoryEntry("assistant", answer));
            if (!turnPaused) {
                responseTokens += extractTokens(response);
            }
            if (turnPaused) {
                paused = true;
                break;
            }
        }
        return new AgentBaselineRun(recordingManager.observedCalls(), lastAnswer, paused,
                retrievedSources.stream().distinct().toList(),
                recordingManager.tokens() + responseTokens);
    }

    private Message toMessage(HistoryEntry entry, PiiMaskingContext pii) {
        return "user".equals(entry.role())
                ? new UserMessage(pii.mask(entry.content()))
                : new AssistantMessage(pii.mask(entry.content()));
    }

    private ToolCallback[] toolCallbacks(AssistantType type, AgentEvalWorld world, String chatId,
                                         PiiMaskingContext pii) {
        List<ToolCallback> callbacks = new ArrayList<>();
        if (type == AssistantType.ASSISTANT) {
            callbacks.addAll(List.of(ToolCallbacks.from(world.ticketTools(chatId))));
        } else if (type == AssistantType.OPS) {
            callbacks.addAll(List.of(ToolCallbacks.from(world.opsTools())));
        }
        return callbacks.stream().
                map(callback -> (ToolCallback) new PiiMaskingToolCallback(callback, pii)).
                toArray(ToolCallback[]::new);
    }

    private Map<String, Object> toDetail(AgentBaselineScenario scenario, AgentBaselineRun run,
                                         AgentBaselineScorer.Score score) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("id", scenario.id());
        detail.put("role", scenario.role());
        detail.put("category", scenario.category());
        detail.put("passed", score.passed());
        detail.put("failures", score.failures());
        List<Map<String, Object>> observedTools = new ArrayList<>();
        for (AgentBaselineObservedCall call : run.observedTools()) {
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("name", call.name());
            tool.put("arguments", call.arguments());
            tool.put("paused", call.paused());
            observedTools.add(tool);
        }
        detail.put("observedTools", observedTools);
        detail.put("answerPreview", preview(run.finalAnswer()));
        detail.put("tokens", run.tokens());
        detail.put("confirmationPaused", run.confirmationPaused());
        detail.put("retrievedSources", run.retrievedSources());
        return detail;
    }

    private String preview(String answer) {
        String normalized = answer == null ? "" : answer.replaceAll("\\s+", " ").trim();
        return normalized.length() <= ANSWER_PREVIEW_LIMIT
                ? normalized
                : normalized.substring(0, ANSWER_PREVIEW_LIMIT) + "…";
    }

    private String extractText(ChatResponse response) {
        return Optional.ofNullable(response).
                map(ChatResponse::getResult).
                map(Generation::getOutput).
                map(AssistantMessage::getText).
                orElse("");
    }

    private int extractTokens(ChatResponse response) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return 0;
        }
        Usage usage = response.getMetadata().getUsage();
        Integer total = usage.getTotalTokens();
        if (total != null) {
            return Math.max(0, total);
        }
        int promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        return Math.max(0, promptTokens + completionTokens);
    }

    private record HistoryEntry(String role, String content) {
    }
}
