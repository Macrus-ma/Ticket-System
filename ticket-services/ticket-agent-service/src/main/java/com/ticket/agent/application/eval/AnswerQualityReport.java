package com.ticket.agent.application.eval;

import java.util.List;

/**
 * 拒答率 / 幻觉率评测报告。
 * <p>
 * 两个主指标对应两件不同的事：
 * <ul>
 *     <li>{@code refusalRate}：无答案题里被正确拒答的比例，衡量「超出知识库时是否诚实拒答」，越高越好；</li>
 *     <li>{@code hallucinationRate}：可答题里无据发挥的比例，衡量「有据可依时是否照章回答」，越低越好。</li>
 * </ul>
 * {@code misRefused} 单独记录「该答却拒答」的可答题数，与拒答率区分开。
 * </p>
 */
public record AnswerQualityReport(
        String model,
        int answerableQuestions,
        int noAnswerQuestions,
        int hallucinated,
        int refusedNoAnswer,
        int misRefused,
        List<VerdictDetail> details
) {

    public AnswerQualityReport {
        details = details == null ? List.of() : List.copyOf(details);
    }

    public double refusalRate() {
        return noAnswerQuestions == 0 ? 0D : (double) refusedNoAnswer / noAnswerQuestions;
    }

    public double hallucinationRate() {
        return answerableQuestions == 0 ? 0D : (double) hallucinated / answerableQuestions;
    }

    /** 误拒率：可答题中被门槛或裁判误拒的比例，越低越好 */
    public double misRefusalRate() {
        return answerableQuestions == 0 ? 0D : (double) misRefused / answerableQuestions;
    }

    /** 全体题拒答率：衡量门槛是否过于保守（无答案拒答 + 可答误拒） */
    public double overallRefusalRate() {
        int total = answerableQuestions + noAnswerQuestions;
        return total == 0 ? 0D : (double) (refusedNoAnswer + misRefused) / total;
    }

    /**
     * @param noAnswer      是否为无答案题（决定该题计入拒答率还是幻觉率）
     * @param answerPreview 回答截断预览，便于离线核对分类是否合理
     */
    public record VerdictDetail(String question, boolean noAnswer, AnswerQuality quality, String answerPreview) {
    }
}
