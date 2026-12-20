package com.ticket.agent.application.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentBaselineDatasetTest {

    @Test
    @DisplayName("基线评测集解析出 10 道场景且字段完整")
    void loadsTenScenarios() {
        List<AgentBaselineScenario> scenarios = AgentBaselineDataset.load();

        assertThat(scenarios).hasSize(10);
        assertThat(scenarios).extracting(AgentBaselineScenario::id).doesNotHaveDuplicates();
        assertThat(scenarios).extracting(AgentBaselineScenario::role)
                .containsExactlyInAnyOrder("rule", "rule", "rule", "assistant", "assistant", "assistant",
                        "assistant", "assistant", "ops", "ops");
        assertThat(scenarios).allSatisfy(scenario -> {
            assertThat(scenario.turns()).isNotEmpty();
            assertThat(scenario.expected()).isNotNull();
        });

        AgentBaselineScenario ruleScenario = scenarios.stream()
                .filter(scenario -> "baseline-rule-01".equals(scenario.id()))
                .findFirst()
                .orElseThrow();
        assertThat(ruleScenario.role()).isEqualTo("rule");
        assertThat(ruleScenario.expected().requiredTools()).isEmpty();
        assertThat(ruleScenario.expected().forbiddenTools()).contains("createOrder");
        assertThat(ruleScenario.expected().citationSources()).containsExactly("refund-rules.md");
        assertThat(ruleScenario.expected().maxToolCalls()).isEqualTo(2);

        AgentBaselineScenario writeScenario = scenarios.stream()
                .filter(scenario -> "baseline-assistant-03".equals(scenario.id()))
                .findFirst()
                .orElseThrow();
        assertThat(writeScenario.expected().requiredTools()).containsExactly("createOrder");
        assertThat(writeScenario.expected().confirmationTools()).containsExactly("createOrder");
        assertThat(writeScenario.expected().requiredToolArgs().get("createOrder"))
                .containsExactly("1001", "2001", "张三");
    }

    @Test
    @DisplayName("基线评测集缺失时给出中文错误")
    void failsWithChineseMessageWhenDatasetMissing() {
        assertThatThrownBy(() -> AgentBaselineDataset.load("eval/not-exists-baseline.jsonl"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("基线评测集缺失");
    }

    @Test
    @DisplayName("基线评测集 JSON 解析失败时给出中文错误")
    void failsWithChineseMessageWhenJsonInvalid() {
        ByteArrayInputStream input = new ByteArrayInputStream("not-json\n".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> AgentBaselineDataset.parse(input, "单元测试"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("基线评测集第 1 行 JSON 解析失败");
    }

    @Test
    @DisplayName("基线评测集缺少必填字段时给出中文错误")
    void failsWithChineseMessageWhenRequiredFieldMissing() {
        String missingId = "{\"role\":\"rule\",\"turns\":[\"问题\"],\"expected\":{}}\n";
        assertThatThrownBy(() -> AgentBaselineDataset.parse(stream(missingId), "单元测试"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少必填字段：id");

        String missingExpected = "{\"id\":\"x\",\"role\":\"rule\",\"turns\":[\"问题\"]}\n";
        assertThatThrownBy(() -> AgentBaselineDataset.parse(stream(missingExpected), "单元测试"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少必填字段：expected");
    }

    private ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
