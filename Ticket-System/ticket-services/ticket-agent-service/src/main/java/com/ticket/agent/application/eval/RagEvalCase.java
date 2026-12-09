package com.ticket.agent.application.eval;

import java.util.List;

/**
 * 一条离线评测样本：问题 + 期望命中的关键词/来源。
 * <p>
 * {@code expectedKeywords} 是「人工判断这道题答对必须能检索到的证据词」，不是标准答案全文；
 * {@code sourceHint} 是出题时依据的知识文件，用来约束“来源正确”。
 * </p>
 */
public record RagEvalCase(String question, List<String> expectedKeywords, String sourceHint) {

    public RagEvalCase {
        expectedKeywords = expectedKeywords == null ? List.of() : List.copyOf(expectedKeywords);
        sourceHint = sourceHint == null ? "" : sourceHint;
    }
}
