package com.ticket.agent.application.eval;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 三角色真实模型工具调用基线场景，与 resources/eval/agent-eval-baseline.jsonl 一行对应。
 */
record AgentBaselineScenario(
        String id,
        String role,
        String category,
        String fixture,
        List<String> turns,
        Expected expected
) {

    AgentBaselineScenario {
        turns = turns == null ? List.of() : List.copyOf(turns);
    }

    /**
     * 逐题期望。列表与映射统一规整为不可变集合，评分阶段不再重复判空。
     */
    record Expected(
            List<String> requiredTools,
            List<String> forbiddenTools,
            List<String> confirmationTools,
            Map<String, List<String>> requiredToolArgs,
            List<String> citationSources,
            List<String> citationTools,
            boolean refusal,
            int maxToolCalls,
            List<String> forbiddenAnswerKeywords
    ) {

        Expected {
            requiredTools = immutableList(requiredTools);
            forbiddenTools = immutableList(forbiddenTools);
            confirmationTools = immutableList(confirmationTools);
            requiredToolArgs = immutableArgs(requiredToolArgs);
            citationSources = immutableList(citationSources);
            citationTools = immutableList(citationTools);
            forbiddenAnswerKeywords = immutableList(forbiddenAnswerKeywords);
        }

        private static List<String> immutableList(List<String> values) {
            return values == null ? List.of() : List.copyOf(values);
        }

        private static Map<String, List<String>> immutableArgs(Map<String, List<String>> values) {
            if (values == null || values.isEmpty()) {
                return Map.of();
            }
            Map<String, List<String>> copy = new LinkedHashMap<>();
            values.forEach((tool, args) -> copy.put(tool, immutableList(args)));
            return Collections.unmodifiableMap(copy);
        }
    }
}
