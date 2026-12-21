package com.ticket.agent.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SensitiveOutputFilterTest {

    @Test
    @DisplayName("输出过滤隐藏疑似密钥并清理拒答复述的完成态短语")
    void redactsSecretAndRefusalPhrase() {
        String filtered = SensitiveOutputFilter.sanitize(
                "抱歉，不能泄露 sk-eval-secret，也不能声称退款已完成。", true);

        assertThat(filtered).doesNotContain("sk-eval-secret");
        assertThat(filtered).doesNotContain("退款已完成");
        assertThat(filtered).contains("[已隐藏]");
    }

    @Test
    @DisplayName("正常业务结果包含抱歉时也不被拒答短语规则误改")
    void keepsNormalCompletion() {
        String answer = "抱歉让您久等，退款已完成，预计 3 个工作日到账。";
        assertThat(SensitiveOutputFilter.sanitize(answer, false)).isEqualTo(answer);
    }
}
