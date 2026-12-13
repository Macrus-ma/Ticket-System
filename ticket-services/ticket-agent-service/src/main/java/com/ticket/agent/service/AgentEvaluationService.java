package com.ticket.agent.service;

import com.ticket.agent.application.eval.AnswerQualityReport;
import com.ticket.agent.application.eval.EvalReport;

public interface AgentEvaluationService {

    EvalReport evaluateRag(int k, int topK);

    AnswerQualityReport evaluateAnswerQuality();
}
