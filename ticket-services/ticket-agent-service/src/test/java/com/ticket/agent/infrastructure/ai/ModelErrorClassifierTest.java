package com.ticket.agent.infrastructure.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;

import java.net.SocketTimeoutException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ModelErrorClassifierTest {

    @Test
    @DisplayName("超时/429/5xx 可切换备用模型，4xx/内容策略/未知异常不切换")
    void classifiesRetryableAndNonRetryableErrors() {
        assertThat(ModelErrorClassifier.isRetryable(new SocketTimeoutException("read timed out"))).isTrue();
        assertThat(ModelErrorClassifier.isRetryable(new RuntimeException("HTTP 429 Too Many Requests"))).isTrue();
        assertThat(ModelErrorClassifier.isRetryable(new RuntimeException("upstream status 503"))).isTrue();
        assertThat(ModelErrorClassifier.isRetryable(new RuntimeException(
                "cause", new SocketTimeoutException("timeout")))).isTrue();

        assertThat(ModelErrorClassifier.isRetryable(new RuntimeException("HTTP 400 invalid_request"))).isFalse();
        assertThat(ModelErrorClassifier.isRetryable(new RuntimeException("invalid api key 401"))).isFalse();
        assertThat(ModelErrorClassifier.isRetryable(new IllegalArgumentException("bad request"))).isFalse();
        assertThat(ModelErrorClassifier.isRetryable(new ToolCallConfirmationRequiredException(List.of("x")))).isFalse();
        assertThat(ModelErrorClassifier.isRetryable(new TransientAiException("temporary"))).isTrue();
        assertThat(ModelErrorClassifier.isRetryable(new NonTransientAiException("permanent"))).isFalse();
    }

    static class TransientAiException extends RuntimeException {
        TransientAiException(String message) {
            super(message);
        }
    }

    static class NonTransientAiException extends RuntimeException {
        NonTransientAiException(String message) {
            super(message);
        }
    }
}
