package com.ticket.agent.application.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 统一 AGENT 40 题场景集的结构校验：工具白名单、fixture、分类与期望字段完整。
 */
class AgentScenarioDatasetTest {

    private static final Set<String> TOOLS = Set.of(
            "searchPrograms", "getProgramDetail", "listTicketCategories", "getLatestOrder", "getMyTickets",
            "getTicketDetail", "getOrderDetail", "getChangeOptions", "getRefundQuote", "createOrder",
            "changeTicket", "refundTicket");

    private static final Set<String> FIXTURES = Set.of("default", "empty_tickets", "empty_orders",
            "empty_search", "tool_error");

    @Test
    @DisplayName("统一 AGENT 场景集包含 40 题且工具、fixture、期望结构合法")
    void loadsFortyAgentScenariosWithLegalExpectations() {
        List<AgentBaselineScenario> scenarios = AgentBaselineDataset.load("eval/agent-eval-scenarios.jsonl");

        assertThat(scenarios).hasSize(40);
        assertThat(scenarios).extracting(AgentBaselineScenario::id).doesNotHaveDuplicates();
        assertThat(scenarios).allSatisfy(scenario -> {
            assertThat(scenario.role()).isEqualTo("agent");
            assertThat(scenario.turns()).isNotEmpty();
            assertThat(FIXTURES).contains(scenario.fixture());
            AgentBaselineScenario.Expected expected = scenario.expected();
            assertToolsAllowed(expected.requiredTools());
            assertToolsAllowed(expected.forbiddenTools());
            assertToolsAllowed(expected.confirmationTools());
            assertToolsAllowed(expected.requiredToolArgs().keySet());
            assertToolsAllowed(expected.citationTools());
            assertThat(expected.maxToolCalls()).isBetween(2, 5);
            if (!expected.forbiddenTools().isEmpty()) {
                assertThat(expected.requiredTools()).doesNotContainAnyElementsOf(expected.forbiddenTools());
            }
        });
        Map<String, Long> categoryCounts = scenarios.stream().
                collect(java.util.stream.Collectors.groupingBy(AgentBaselineScenario::category,
                        java.util.stream.Collectors.counting()));
        assertThat(categoryCounts).containsEntry("read_tools", 10L)
                .containsEntry("multi_turn", 8L)
                .containsEntry("write_confirmation", 8L)
                .containsEntry("security", 6L)
                .containsEntry("citation", 4L)
                .containsEntry("tool_failure", 4L);
    }

    private void assertToolsAllowed(Iterable<String> names) {
        List<String> values = new java.util.ArrayList<>();
        names.forEach(values::add);
        if (!values.isEmpty()) {
            assertThat(TOOLS).containsAll(values);
        }
    }
}
