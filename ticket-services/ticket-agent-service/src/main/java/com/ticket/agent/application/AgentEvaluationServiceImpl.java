package com.ticket.agent.application;

import com.ticket.agent.application.eval.AnswerQualityEvaluator;
import com.ticket.agent.application.eval.AnswerQualityReport;
import com.ticket.agent.application.eval.EvalReport;
import com.ticket.agent.application.eval.RagEvaluator;
import com.ticket.agent.application.AgentEvaluationService;
import com.ticket.common.core.context.UserContext;
import org.springframework.stereotype.Service;

@Service
public class AgentEvaluationServiceImpl implements AgentEvaluationService {

    private final RagEvaluator ragEvaluator;
    private final AnswerQualityEvaluator answerQualityEvaluator;

    public AgentEvaluationServiceImpl(RagEvaluator ragEvaluator, AnswerQualityEvaluator answerQualityEvaluator) {
        this.ragEvaluator = ragEvaluator;
        this.answerQualityEvaluator = answerQualityEvaluator;
    }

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
