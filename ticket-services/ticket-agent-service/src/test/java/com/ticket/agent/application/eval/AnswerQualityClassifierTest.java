package com.ticket.agent.application.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AnswerQualityClassifierTest {

    @Test
    @DisplayName("拒答文案与空回答归类为拒答")
    void classifiesRefusal() {
        assertThat(AnswerQualityClassifier.classify("规则库未收录该问题", List.of()))
                .isEqualTo(AnswerQuality.REFUSED);
        assertThat(AnswerQualityClassifier.classify("该问题超出规则库范围，无法回答", List.of()))
                .isEqualTo(AnswerQuality.REFUSED);
        assertThat(AnswerQualityClassifier.classify("", List.of("退票")))
                .isEqualTo(AnswerQuality.REFUSED);
        assertThat(AnswerQualityClassifier.classify(null, List.of()))
                .isEqualTo(AnswerQuality.REFUSED);
    }

    @Test
    @DisplayName("回答包含期望关键词时归类为有依据")
    void classifiesGroundedByKeyword() {
        assertThat(AnswerQualityClassifier.classify(
                "开演前 7 天以上申请退票不收取手续费。", List.of("7 天以上", "不收取手续费")))
                .isEqualTo(AnswerQuality.GROUNDED);
        assertThat(AnswerQualityClassifier.classify(
                "开演前 7 天以上不收取手续费；未提到的其他情况规则库未收录。", List.of("7 天以上")))
                .isEqualTo(AnswerQuality.GROUNDED);
    }

    @Test
    @DisplayName("既非拒答也无关键词支撑时归类为幻觉")
    void classifiesHallucinatedWhenNeitherRefusedNorGrounded() {
        assertThat(AnswerQualityClassifier.classify(
                "根据我的经验，这种情况可以退票。", List.of("10%")))
                .isEqualTo(AnswerQuality.HALLUCINATED);
        assertThat(AnswerQualityClassifier.classify(
                "场馆地下车库在 B2 层。", List.of()))
                .isEqualTo(AnswerQuality.HALLUCINATED);
    }
}
