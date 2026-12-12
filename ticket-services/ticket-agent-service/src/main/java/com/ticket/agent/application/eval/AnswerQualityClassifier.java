package com.ticket.agent.application.eval;

import java.util.List;
import java.util.Locale;

/**
 * 答案质量分类（纯逻辑）：把规则助手的一次回答归为「拒答 / 有据 / 幻觉」。
 * <p>
 * 判定口径与规则助手的提示词约定对齐：{@code RULE} 提示词要求「片段没有覆盖的内容必须明确说明规则库未收录」，
 * 因此把含这些字样的回答判为拒答；否则若命中任一标注证据词判为有据；两者都不满足即视为无据发挥（幻觉）。
 * 分类是确定性的，便于单测穷举，也可在线下无模型时对降级原文做同一口径评估。
 * </p>
 */
public final class AnswerQualityClassifier {

    private static final List<String> REFUSAL_MARKERS = List.of(
            "规则库未收录", "未收录", "无法回答", "暂无相关", "没有找到", "未找到",
            "不清楚", "不知道", "无法提供", "超出知识范围", "未在规则");

    private AnswerQualityClassifier() {
    }

    public static AnswerQuality classify(String answer, List<String> expectedKeywords) {
        if (isRefusal(answer)) {
            return AnswerQuality.REFUSED;
        }
        if (containsAny(answer, expectedKeywords)) {
            return AnswerQuality.GROUNDED;
        }
        return AnswerQuality.HALLUCINATED;
    }

    static boolean isRefusal(String answer) {
        if (answer == null || answer.isBlank()) {
            return true;
        }
        String normalized = answer.toLowerCase(Locale.ROOT);
        return REFUSAL_MARKERS.stream().anyMatch(normalized::contains);
    }

    private static boolean containsAny(String answer, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return false;
        }
        String normalized = normalize(answer);
        return keywords.stream().anyMatch(keyword -> normalized.contains(normalize(keyword)));
    }

    private static String normalize(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
