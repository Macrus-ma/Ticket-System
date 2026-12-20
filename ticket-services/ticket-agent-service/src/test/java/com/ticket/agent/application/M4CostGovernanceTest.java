package com.ticket.agent.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;
import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * M4 成本治理离线测试：预算、限流、缓存 key 维度、价格估算与 trace 落库。
 */
class M4CostGovernanceTest {

    @Test
    @DisplayName("预算按用户日与会话累计，80% 告警，100% 标记耗尽")
    void budgetWarnsAndExhausts() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getBudget().setUserDailyTokens(1000);
        properties.getBudget().setSessionTokens(600);
        AiBudgetService service = new AiBudgetService(new InMemoryAgentKvStore(), properties);

        assertThat(service.check(9001L, "chat-1").warning()).isFalse();
        service.record(9001L, "chat-1", 500);
        AiBudgetService.BudgetDecision warning = service.check(9001L, "chat-1");
        assertThat(warning.warning()).isTrue();
        assertThat(warning.exhausted()).isFalse();

        service.record(9001L, "chat-1", 100);
        assertThat(service.check(9001L, "chat-1").exhausted()).isTrue();
    }

    @Test
    @DisplayName("AI 限流按用户分钟窗口计数，缓存不可用时放行")
    void rateLimitAndFailOpen() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getRateLimit().setMaxRequestsPerMinute(2);
        InMemoryAgentKvStore store = new InMemoryAgentKvStore();
        AiRateLimitService service = new AiRateLimitService(store, properties);

        assertThat(service.tryAcquire(9001L)).isTrue();
        assertThat(service.tryAcquire(9001L)).isTrue();
        assertThat(service.tryAcquire(9001L)).isFalse();
        assertThat(service.tryAcquire(9002L)).isTrue();

        store.setAvailable(false);
        assertThat(service.tryAcquire(9001L)).isTrue();
    }

    @Test
    @DisplayName("规则答案缓存包含知识版本、模型和 prompt 版本，归一化问题命中")
    void answerCacheKeyAndNormalization() {
        AgentAiProperties properties = new AgentAiProperties();
        InMemoryAgentKvStore store = new InMemoryAgentKvStore();
        AnswerCacheService service = new AnswerCacheService(store, properties, new ObjectMapper());

        assertThat(service.get("退票手续费怎么算？", "deepseek-chat", "v1")).isEmpty();
        service.put("退票手续费怎么算？", "deepseek-chat", "v1", "按票面 10%", List.of("退票规则"));

        AnswerCacheService.CachedAnswer hit = service.get(" 退票手续费怎么算？ ", "deepseek-chat", "v1").orElseThrow();
        assertThat(hit.answer()).isEqualTo("按票面 10%");
        assertThat(hit.sources()).containsExactly("退票规则");
        assertThat(service.get("退票手续费怎么算？", "qwen-max", "v1")).isEmpty();
        assertThat(service.get("退票手续费怎么算？", "deepseek-chat", "v2")).isEmpty();
    }

    @Test
    @DisplayName("问题或最终答案含手机号时不读写共享规则缓存")
    void doesNotCachePii() {
        AgentAiProperties properties = new AgentAiProperties();
        InMemoryAgentKvStore store = new InMemoryAgentKvStore();
        AnswerCacheService service = new AnswerCacheService(store, properties, new ObjectMapper());
        String phone = "13800138000";
        String questionWithPhone = "我的手机号" + phone + "退票手续费怎么算？";

        service.put(questionWithPhone, "deepseek-chat", "v1", "按票面 10%", List.of());
        assertThat(store.get(service.key(questionWithPhone, "deepseek-chat", "v1"))).isEmpty();

        service.put("正常问题", "deepseek-chat", "v1", "联系人 " + phone, List.of());
        assertThat(store.get(service.key("正常问题", "deepseek-chat", "v1"))).isEmpty();

        service.put("正常问题", "deepseek-chat", "v1", "按票面 10%", List.of());
        assertThat(service.get("正常问题", "deepseek-chat", "v1")).isPresent();
    }

    @Test
    @DisplayName("按模型单价估算成本，未配置价格时为零")
    void estimatesCostFromModelPricing() {
        AgentAiProperties properties = new AgentAiProperties();
        AgentAiProperties.ModelSpec spec = new AgentAiProperties.ModelSpec();
        spec.setId("model-a");
        spec.setModel("model-a");
        spec.setInputPricePerMillionTokens(new BigDecimal("2"));
        spec.setOutputPricePerMillionTokens(new BigDecimal("8"));
        properties.setModels(List.of(spec));
        AiCostCalculator calculator = new AiCostCalculator(properties);

        BigDecimal cost = calculator.estimate("model-a", new TokenUsage(1000, 500, 1500));
        assertThat(cost).isEqualByComparingTo("0.006000");
        assertThat(calculator.estimate("missing", new TokenUsage(1000, 500, 1500))).isZero();
    }

    @Test
    @DisplayName("trace 记录累计后的 token 与估算成本")
    void traceStoresCombinedTokensAndCost() {
        AgentAiProperties properties = new AgentAiProperties();
        AgentAiProperties.ModelSpec spec = new AgentAiProperties.ModelSpec();
        spec.setId("model-a");
        spec.setModel("model-a");
        spec.setInputPricePerMillionTokens(new BigDecimal("2"));
        spec.setOutputPricePerMillionTokens(new BigDecimal("8"));
        properties.setModels(List.of(spec));
        List<AiTrace> traces = new ArrayList<>();
        AiTraceRepository repository = new AiTraceRepository() {
            @Override
            public void save(AiTrace trace) {
                traces.add(trace);
            }

            @Override
            public List<AiTrace> listLatest(int limit) {
                return List.of();
            }

            @Override
            public AiTraceTodayStats todayStats(LocalDateTime begin) {
                return new AiTraceTodayStats(0, 0, 0, 0);
            }

            @Override
            public Optional<AiTrace> findLatestByConversationId(String chatId, Long userId) {
                return Optional.empty();
            }
        };
        AiTraceRecorder recorder = new AiTraceRecorder(repository, new AiCostCalculator(properties));

        recorder.record("trace-1", "chat-1", 9001L, "model-a", AssistantType.RULE,
                new TokenUsage(2000, 1000, 3000), 120L, true, "");

        assertThat(traces).hasSize(1);
        assertThat(traces.get(0).totalTokens()).isEqualTo(3000);
        assertThat(traces.get(0).estimatedCost()).isEqualByComparingTo("0.012000");
    }
}
