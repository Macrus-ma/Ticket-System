package com.ticket.agent.application.guard;

import com.ticket.agent.application.AiRoundRecorder;
import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.ai.AiToolRoundAdvisor;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.model.tool.DefaultToolCallingManager;

import java.util.List;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

class AnswerJudgeServiceTest {

    @Test
    @DisplayName("三态解析：unsupported 不会被误判成 supported")
    void parsesThreeStates() {
        assertThat(AnswerJudgeService.parseVerdict("supported")).contains(JudgeVerdict.SUPPORTED);
        assertThat(AnswerJudgeService.parseVerdict("partial")).contains(JudgeVerdict.PARTIAL);
        assertThat(AnswerJudgeService.parseVerdict("unsupported")).contains(JudgeVerdict.UNSUPPORTED);
        assertThat(AnswerJudgeService.parseVerdict("The answer is NOT SUPPORTED by evidence"))
                .contains(JudgeVerdict.UNSUPPORTED);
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

    private AnswerJudgeService service(AgentAiProperties properties) {
        AiModelRegistry registry = new AiModelRegistry(properties,
                DefaultToolCallingManager.builder().build(),
                new AiToolRoundAdvisor(new AiRoundRecorder(null)));
        return new AnswerJudgeService(registry, properties, Executors.newVirtualThreadPerTaskExecutor());
    }
}
