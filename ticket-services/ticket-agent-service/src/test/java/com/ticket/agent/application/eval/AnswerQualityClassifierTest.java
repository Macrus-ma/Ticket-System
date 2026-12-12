package com.ticket.agent.application.eval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AnswerQualityClassifierTest {

    @Test
    void classifiesRefusal() {
        assertEquals(AnswerQuality.REFUSED, AnswerQualityClassifier.classify("规则库未收录该问题", List.of()));
        assertEquals(AnswerQuality.REFUSED, AnswerQualityClassifier.classify("该问题超出规则库范围，无法回答", List.of()));
        assertEquals(AnswerQuality.REFUSED, AnswerQualityClassifier.classify("", List.of("退票")));
        assertEquals(AnswerQuality.REFUSED, AnswerQualityClassifier.classify(null, List.of()));
    }

    @Test
    void classifiesGroundedByKeyword() {
        assertEquals(AnswerQuality.GROUNDED, AnswerQualityClassifier.classify(
                "开演前 7 天以上申请退票不收取手续费。", List.of("7 天以上", "不收取手续费")));
    }

    @Test
    void classifiesHallucinatedWhenNeitherRefusedNorGrounded() {
        assertEquals(AnswerQuality.HALLUCINATED, AnswerQualityClassifier.classify(
                "根据我的经验，这种情况可以退票。", List.of("10%")));
        assertEquals(AnswerQuality.HALLUCINATED, AnswerQualityClassifier.classify(
                "场馆地下车库在 B2 层。", List.of()));
    }
}
