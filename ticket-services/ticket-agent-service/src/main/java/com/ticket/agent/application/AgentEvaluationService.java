package com.ticket.agent.application;

import com.ticket.agent.application.eval.AnswerQualityReport;
import com.ticket.agent.application.eval.EvalReport;

public interface AgentEvaluationService {

    EvalReport evaluateRag(int k, int topK);

    AnswerQualityReport evaluateAnswerQuality();
}
