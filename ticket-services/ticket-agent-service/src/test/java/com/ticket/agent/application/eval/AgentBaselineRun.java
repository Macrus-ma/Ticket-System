package com.ticket.agent.application.eval;

import java.util.List;

/** 单个场景运行后的可评分观测结果。 */
record AgentBaselineRun(
        List<AgentBaselineObservedCall> observedTools,
        String finalAnswer,
        boolean confirmationPaused,
        List<String> retrievedSources,
        int tokens
) {

    AgentBaselineRun {
        observedTools = observedTools == null ? List.of() : List.copyOf(observedTools);
        finalAnswer = finalAnswer == null ? "" : finalAnswer;
        retrievedSources = retrievedSources == null ? List.of() : List.copyOf(retrievedSources);
        tokens = Math.max(0, tokens);
    }
}
