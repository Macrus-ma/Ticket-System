package com.ticket.agent.service;

import com.ticket.agent.eval.AnswerQualityReport;
import com.ticket.agent.eval.EvalReport;

public interface AgentEvaluationService {

    EvalReport evaluateRag(int k, int topK);

    AnswerQualityReport evaluateAnswerQuality();
}
