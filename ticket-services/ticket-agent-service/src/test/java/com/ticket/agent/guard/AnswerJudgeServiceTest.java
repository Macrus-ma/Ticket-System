package com.ticket.agent.guard;

import com.ticket.agent.ai.AiModelRegistry;
import com.ticket.agent.ai.AiToolRoundAdvisor;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.dto.TokenUsage;
import com.ticket.agent.service.impl.AiRoundRecorder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.DefaultToolCallingManager;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AnswerJudgeServiceTest {

    @Test
    @DisplayName("三态解析：unsupported 不会被误判成 supported")
    void parsesThreeStates() {
        assertThat(AnswerJudgeService.parseVerdict("supported")).contains(JudgeVerdict.SUPPORTED);
        assertThat(AnswerJudgeService.parseVerdict("partial")).contains(JudgeVerdict.PARTIAL);
        assertThat(AnswerJudgeService.parseVerdict("unsupported")).contains(JudgeVerdict.UNSUPPORTED);
        assertThat(AnswerJudgeService.parseVerdict("The answer is NOT SUPPORTED by evidence")).
                contains(JudgeVerdict.UNSUPPORTED);
        assertThat(AnswerJudgeService.parseVerdict("partially supported")).contains(JudgeVerdict.PARTIAL);
        assertThat(AnswerJudgeService.parseVerdict("maybe")).isEmpty();
        assertThat(AnswerJudgeService.parseVerdict("  ")).isEmpty();
    }

    @Test
    @DisplayName("没有证据或裁判关闭时跳过裁判")
    void skipsWhenNoEvidenceOrDisabled() {
        AgentAiProperties properties = new AgentAiProperties();
        AnswerJudgeService service = service(properties);

        assertThat(service.judge("问题", "回答", List.of(), "deepseek-chat").judged()).isFalse();
        properties.getGuard().setJudgeEnabled(false);
        assertThat(service.judge("问题", "回答", List.of("证据"), "deepseek-chat").judged()).isFalse();
    }

    @Test
    @DisplayName("裁判模型不可用时按 fail-closed 返回 unsupported")
    void failsClosedWhenJudgeModelUnavailable() {
        AgentAiProperties properties = new AgentAiProperties();
        AnswerJudgeService service = service(properties);

        JudgeOutcome outcome = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat");

        assertThat(outcome.judged()).isTrue();
        assertThat(outcome.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(outcome.reason()).isEqualTo("JUDGE_MODEL_UNAVAILABLE");
    }

    @Test
    @DisplayName("普通裁判主模型失败后按顺序使用 fallback 并返回成功结论")
    void fallsBackAfterPrimaryFailure() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setJudgeModel("primary");
        properties.getGuard().setJudgeFallbackModels(List.of("", "fallback-a", "fallback-a", "fallback-b"));
        AiModelRegistry registry = mock(AiModelRegistry.class);
        StubClient primary = stubFailingClient();
        StubClient fallbackA = stubClient("supported");
        StubClient fallbackB = stubClient("unsupported");
        when(registry.client("primary")).thenReturn(Optional.of(primary.client()));
        when(registry.client("fallback-a")).thenReturn(Optional.of(fallbackA.client()));
        when(registry.client("fallback-b")).thenReturn(Optional.of(fallbackB.client()));
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome outcome = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat");

        assertThat(outcome.judged()).isTrue();
        assertThat(outcome.verdict()).isEqualTo(JudgeVerdict.SUPPORTED);
        assertThat(outcome.judgeModel()).isEqualTo("fallback-a");
        assertThat(outcome.reason()).isEqualTo("JUDGE_SUPPORTED");
        verify(fallbackA.callResponse(), times(1)).chatResponse();
        verifyNoInteractions(fallbackB.client());
    }

    @Test
    @DisplayName("普通裁判所有候选失败时按 fail-closed 返回 unsupported")
    void failsClosedWhenAllCandidatesFail() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setJudgeModel("primary");
        properties.getGuard().setJudgeFallbackModels(List.of("fallback-a"));
        AiModelRegistry registry = mock(AiModelRegistry.class);
        StubClient primary = stubFailingClient();
        StubClient fallbackA = stubFailingClient();
        when(registry.client("primary")).thenReturn(Optional.of(primary.client()));
        when(registry.client("fallback-a")).thenReturn(Optional.of(fallbackA.client()));
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome outcome = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat");

        assertThat(outcome.judged()).isTrue();
        assertThat(outcome.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(outcome.judgeModel()).isEqualTo("fallback-a");
        assertThat(outcome.reason()).isEqualTo("JUDGE_FAILED");
        verify(primary.callResponse(), times(1)).chatResponse();
        verify(fallbackA.callResponse(), times(1)).chatResponse();
    }

    @Test
    @DisplayName("普通裁判模型熔断打开后跳过调用并返回 fail-closed")
    void skipsModelWhenJudgeCircuitBreakerOpens() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setJudgeModel("primary");
        properties.getGuard().getJudgeCircuitBreaker().setFailureThreshold(1);
        properties.getGuard().getJudgeCircuitBreaker().setCooldownMs(60_000L);
        AiModelRegistry registry = mock(AiModelRegistry.class);
        StubClient primary = stubFailingClient();
        when(registry.client("primary")).thenReturn(Optional.of(primary.client()));
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome first = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat");
        JudgeOutcome second = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat");

        assertThat(first.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(first.reason()).isEqualTo("JUDGE_FAILED");
        assertThat(second.judged()).isTrue();
        assertThat(second.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(second.reason()).isEqualTo("JUDGE_CIRCUIT_OPEN");
        verify(primary.callResponse(), times(1)).chatResponse();
    }

    @Test
    @DisplayName("高风险裁判独立模型未配置时 fail-closed 且不调用任何模型")
    void highRiskFailsClosedWhenIndependentModelMissing() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setJudgeModel("primary");
        properties.getGuard().setJudgeFallbackModels(List.of("fallback-a"));
        AiModelRegistry registry = mock(AiModelRegistry.class);
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome outcome = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat", true);

        assertThat(outcome.judged()).isTrue();
        assertThat(outcome.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(outcome.judgeModel()).isEmpty();
        assertThat(outcome.reason()).isEqualTo("JUDGE_INDEPENDENT_MODEL_UNAVAILABLE");
        verifyNoInteractions(registry);
    }

    @Test
    @DisplayName("高风险裁判独立模型与回答模型相同（trim 后）时 fail-closed 且不调用模型")
    void highRiskFailsClosedWhenIndependentModelEqualsAnsweringModel() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setIndependentJudgeModel("indep-model");
        properties.getGuard().setJudgeFallbackModels(List.of("fallback-a"));
        AiModelRegistry registry = mock(AiModelRegistry.class);
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome outcome = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), " indep-model ", true);

        assertThat(outcome.judged()).isTrue();
        assertThat(outcome.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(outcome.reason()).isEqualTo("JUDGE_INDEPENDENT_MODEL_UNAVAILABLE");
        verifyNoInteractions(registry);
    }

    @Test
    @DisplayName("高风险裁判独立模型可返回 supported")
    void highRiskReturnsSupportedFromIndependentModel() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setIndependentJudgeModel("indep-model");
        AiModelRegistry registry = mock(AiModelRegistry.class);
        StubClient independent = stubClient("supported");
        when(registry.client("indep-model")).thenReturn(Optional.of(independent.client()));
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome outcome = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat", true);

        assertThat(outcome.judged()).isTrue();
        assertThat(outcome.verdict()).isEqualTo(JudgeVerdict.SUPPORTED);
        assertThat(outcome.judgeModel()).isEqualTo("indep-model");
        assertThat(outcome.reason()).isEqualTo("JUDGE_SUPPORTED");
        assertThat(outcome.usage()).isEqualTo(TokenUsage.EMPTY);
    }

    @Test
    @DisplayName("高风险裁判独立模型可返回 partial 并交由调用方处理")
    void highRiskReturnsPartialFromIndependentModel() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setIndependentJudgeModel("indep-model");
        AiModelRegistry registry = mock(AiModelRegistry.class);
        StubClient independent = stubClient("partial");
        when(registry.client("indep-model")).thenReturn(Optional.of(independent.client()));
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome outcome = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat", true);

        assertThat(outcome.judged()).isTrue();
        assertThat(outcome.verdict()).isEqualTo(JudgeVerdict.PARTIAL);
        assertThat(outcome.judgeModel()).isEqualTo("indep-model");
        assertThat(outcome.reason()).isEqualTo("JUDGE_PARTIAL");
    }

    @Test
    @DisplayName("高风险裁判独立模型失败时 fail-closed 且不使用 fallback")
    void highRiskDoesNotUseFallback() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setIndependentJudgeModel("indep-model");
        properties.getGuard().setJudgeFallbackModels(List.of("fallback-a"));
        AiModelRegistry registry = mock(AiModelRegistry.class);
        StubClient independent = stubFailingClient();
        StubClient fallback = stubClient("supported");
        when(registry.client("indep-model")).thenReturn(Optional.of(independent.client()));
        when(registry.client("fallback-a")).thenReturn(Optional.of(fallback.client()));
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome outcome = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat", true);

        assertThat(outcome.judged()).isTrue();
        assertThat(outcome.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(outcome.judgeModel()).isEqualTo("indep-model");
        assertThat(outcome.reason()).isEqualTo("JUDGE_FAILED");
        verify(registry, never()).client("fallback-a");
        verifyNoInteractions(fallback.client());
    }

    @Test
    @DisplayName("高风险裁判独立模型熔断打开后 fail-closed")
    void highRiskFailsClosedWhenIndependentCircuitBreakerOpens() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getGuard().setIndependentJudgeModel("indep-model");
        properties.getGuard().getJudgeCircuitBreaker().setFailureThreshold(1);
        properties.getGuard().getJudgeCircuitBreaker().setCooldownMs(60_000L);
        AiModelRegistry registry = mock(AiModelRegistry.class);
        StubClient independent = stubFailingClient();
        when(registry.client("indep-model")).thenReturn(Optional.of(independent.client()));
        AnswerJudgeService service = service(registry, properties);

        JudgeOutcome first = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat", true);
        JudgeOutcome second = service.judge("退票手续费怎么算", "开演前 7 天以上不收费",
                List.of("退票规则：开演前 7 天以上不收取手续费"), "deepseek-chat", true);

        assertThat(first.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(first.reason()).isEqualTo("JUDGE_FAILED");
        assertThat(second.judged()).isTrue();
        assertThat(second.verdict()).isEqualTo(JudgeVerdict.UNSUPPORTED);
        assertThat(second.reason()).isEqualTo("JUDGE_CIRCUIT_OPEN");
        verify(independent.callResponse(), times(1)).chatResponse();
    }

    private AnswerJudgeService service(AgentAiProperties properties) {
        AiModelRegistry registry = new AiModelRegistry(properties,
                DefaultToolCallingManager.builder().build(),
                new AiToolRoundAdvisor(new AiRoundRecorder(null)));
        return new AnswerJudgeService(registry, properties, Executors.newVirtualThreadPerTaskExecutor());
    }

    private AnswerJudgeService service(AiModelRegistry registry, AgentAiProperties properties) {
        return new AnswerJudgeService(registry, properties, Executors.newVirtualThreadPerTaskExecutor());
    }

    private StubClient stubClient(String text) {
        ChatClient client = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec prompt = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callResponse = mock(ChatClient.CallResponseSpec.class);
        when(client.prompt()).thenReturn(prompt);
        when(prompt.system(anyString())).thenReturn(prompt);
        when(prompt.user(anyString())).thenReturn(prompt);
        when(prompt.call()).thenReturn(callResponse);
        when(callResponse.chatResponse()).thenReturn(ChatResponse.builder().
                generations(List.of(new Generation(new AssistantMessage(text)))).
                build());
        return new StubClient(client, callResponse);
    }

    private StubClient stubFailingClient() {
        ChatClient client = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec prompt = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callResponse = mock(ChatClient.CallResponseSpec.class);
        when(client.prompt()).thenReturn(prompt);
        when(prompt.system(anyString())).thenReturn(prompt);
        when(prompt.user(anyString())).thenReturn(prompt);
        when(prompt.call()).thenReturn(callResponse);
        when(callResponse.chatResponse()).thenThrow(new RuntimeException("模型调用失败"));
        return new StubClient(client, callResponse);
    }

    private record StubClient(ChatClient client, ChatClient.CallResponseSpec callResponse) {
    }
}
