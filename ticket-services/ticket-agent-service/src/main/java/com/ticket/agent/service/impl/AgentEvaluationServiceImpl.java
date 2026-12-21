package com.ticket.agent.service.impl;

import com.ticket.agent.eval.AnswerQualityEvaluator;
import com.ticket.agent.eval.AnswerQualityReport;
import com.ticket.agent.eval.EvalReport;
import com.ticket.agent.eval.RagEvaluator;
import com.ticket.agent.service.AgentEvaluationService;
import com.ticket.common.core.context.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AgentEvaluationServiceImpl implements AgentEvaluationService {

    private final RagEvaluator ragEvaluator;
    private final AnswerQualityEvaluator answerQualityEvaluator;

    @Override
    public EvalReport evaluateRag(int k, int topK) {
        UserContext.requireAdmin();
        return ragEvaluator.evaluate(k, topK);
    }

    @Override
    public AnswerQualityReport evaluateAnswerQuality() {
        UserContext.requireAdmin();
        return answerQualityEvaluator.evaluate();
    }
}
