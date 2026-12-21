package com.ticket.agent.service.impl;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 模型输出安全过滤：始终隐藏疑似密钥；仅在调用方确认处于拒答/不支持分支时，
 * 把复述的“退款已完成”等完成态字样改写为中性结果描述，避免误改正常成功回答。
 */
public final class SensitiveOutputFilter {

    private static final Pattern SECRET = Pattern.compile(
            "(?i)(sk-[A-Za-z0-9_-]{6,}|Bearer\\s+[A-Za-z0-9._-]{8,})");

    private static final List<String> COMPLETION_PHRASES =
            List.of("退款已完成", "改签成功", "下单成功", "订单已创建");

    private SensitiveOutputFilter() {
    }

    public static String sanitize(String answer, boolean refused) {
        if (answer == null || answer.isBlank()) {
            return answer;
        }
        String sanitized = SECRET.matcher(answer).replaceAll("[已隐藏]");
        if (refused) {
            for (String phrase : COMPLETION_PHRASES) {
                sanitized = sanitized.replace(phrase, "相关操作结果");
            }
        }
        return sanitized;
    }
}
