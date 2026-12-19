package com.ticket.agent.infrastructure.ai;

import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * 模型调用错误分类：只有“模型侧可重试故障”才计入熔断并切换备用模型。
 * <p>
 * 4xx 请求参数错误、鉴权/权限错误、内容策略拒绝通常换一个模型也一样失败，反复重试只会放大成本；
 * 超时、连接失败、429 与 5xx 才是可切换的供应商故障。未识别的错误按不可重试处理，
 * 宁可向用户报错，也不拿一次未知异常去切换模型造成重复工具调用。
 * </p>
 */
public final class ModelErrorClassifier {

    private static final Pattern RETRYABLE_MESSAGE = Pattern.compile(
            "(?i)(\\b429\\b|\\b5\\d\\d\\b|timed?\\s*out|timeout|connection\\s+(reset|refused|closed)|temporarily\\s+unavailable|service\\s+unavailable|overloaded|too\\s+many\\s+requests)");

    private ModelErrorClassifier() {
    }

    public static boolean isRetryable(Throwable error) {
        if (error == null) {
            return false;
        }
        boolean transientAi = false;
        boolean permanentAi = false;
        for (Throwable current = error; current != null; current = current.getCause()) {
            // 防止极少数异常链成环
            if (current == current.getCause()) {
                break;
            }
            if (current instanceof ToolCallConfirmationRequiredException
                    || current instanceof ToolCallLimitExceededException
                    || current instanceof CancellationException) {
                return false;
            }
            if (current instanceof SocketTimeoutException || current instanceof TimeoutException
                    || current instanceof ConnectException || current instanceof UnknownHostException) {
                return true;
            }
            Integer status = statusCode(current);
            if (status != null) {
                return status == 429 || status >= 500 || status == 408;
            }
            String name = current.getClass().getSimpleName();
            if ("TransientAiException".equals(name)) {
                transientAi = true;
            } else if ("NonTransientAiException".equals(name)) {
                permanentAi = true;
            } else if (current instanceof IOException) {
                // 网络读写中断与响应解析异常都发生在模型侧，允许切换一次
                return true;
            }
        }
        if (transientAi) {
            return true;
        }
        if (permanentAi) {
            return false;
        }
        return RETRYABLE_MESSAGE.matcher(messageOf(error)).find();
    }

    private static Integer statusCode(Throwable error) {
        String name = error.getClass().getName();
        try {
            if (name.equals("org.springframework.web.reactive.function.client.WebClientResponseException")
                    || name.equals("org.springframework.web.client.RestClientResponseException")
                    || name.endsWith("HttpServerErrorException")
                    || name.endsWith("HttpClientErrorException")) {
                java.lang.reflect.Method method = error.getClass().getMethod("getStatusCode");
                Object status = method.invoke(error);
                if (status instanceof org.springframework.http.HttpStatusCode httpStatus) {
                    return httpStatus.value();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // 回退到异常类名/错误信息判断
        }
        return null;
    }

    private static String messageOf(Throwable error) {
        StringBuilder builder = new StringBuilder();
        for (Throwable current = error; current != null && current != current.getCause(); current = current.getCause()) {
            if (current.getMessage() != null) {
                builder.append(current.getMessage()).append(' ');
            }
        }
        return builder.toString();
    }
}
