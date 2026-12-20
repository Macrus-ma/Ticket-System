package com.ticket.agent.application.pii;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一次模型调用链路的 PII 占位符上下文。
 * <p>
 * 为什么用稳定占位符而不是直接打星号：模型需要理解“这是同一个手机号”，后续工具参数和最终回答还要还原；
 * 同一敏感值在同一上下文内始终映射到同一个占位符，脱敏后的文本仍可被模型正常引用。
 * 映射只保留在当前请求/确认单的内存或短期 Redis 中，不落库。
 * </p>
 */
public final class PiiMaskingContext {

    private static final Pattern EMAIL = Pattern.compile(
            "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}(?![A-Za-z0-9.-])");

    /** 18 位身份证：17 位数字 + 校验位（数字或 X）。 */
    private static final Pattern ID_CARD = Pattern.compile("(?<![0-9A-Za-z])\\d{17}[0-9Xx](?![0-9A-Za-z])");

    /** 16~19 位银行卡：还会做 Luhn 校验，避免把订单号等普通长数字误判。 */
    private static final Pattern BANK_CARD = Pattern.compile("(?<![0-9A-Za-z])\\d{16,19}(?![0-9A-Za-z])");

    private static final Pattern PHONE = Pattern.compile("(?<![0-9A-Za-z])1[3-9]\\d{9}(?![0-9A-Za-z])");

    private final Map<String, String> placeholderToOriginal = new LinkedHashMap<>();

    private final Map<String, String> originalToPlaceholder = new LinkedHashMap<>();

    private final Map<PiiType, Integer> counters = new EnumMap<>(PiiType.class);

    public PiiMaskingContext() {
    }

    /**
     * 从确认单恢复上下文：两步确认跨请求续跑时，模型历史里仍是占位符，最终回答仍需还原。
     */
    public PiiMaskingContext(Map<String, String> snapshot) {
        if (snapshot == null) {
            return;
        }
        snapshot.forEach((placeholder, original) -> {
            placeholderToOriginal.put(placeholder, original);
            originalToPlaceholder.put(original, placeholder);
        });
    }

    public enum PiiType {
        PHONE, ID_CARD, EMAIL, BANK_CARD
    }

    /**
     * 将文本中的强身份信息替换为稳定占位符；任何内部异常都转换为 {@link PiiMaskingException} 以便 fail-closed。
     */
    public String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        try {
            String masked = replace(text, EMAIL, PiiType.EMAIL, null);
            masked = replace(masked, ID_CARD, PiiType.ID_CARD, null);
            masked = replace(masked, BANK_CARD, PiiType.BANK_CARD, PiiMaskingContext::isLuhnValid);
            masked = replace(masked, PHONE, PiiType.PHONE, null);
            return masked;
        } catch (PiiMaskingException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PiiMaskingException("敏感信息脱敏失败", e);
        }
    }

    /**
     * 检测文本是否包含会被脱敏的强身份信息；检测异常按包含敏感信息处理，供共享缓存等场景失败关闭。
     */
    public static boolean containsSensitive(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        try {
            return !new PiiMaskingContext().mask(text).equals(text);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /**
     * 把占位符还原为原文。仅用于返回给本系统的用户/落库前，不得把结果再次发给第三方模型。
     */
    public String restore(String text) {
        if (text == null || text.isEmpty() || placeholderToOriginal.isEmpty()) {
            return text;
        }
        try {
            String restored = text;
            for (Map.Entry<String, String> entry : placeholderToOriginal.entrySet()) {
                restored = restored.replace(entry.getKey(), entry.getValue());
            }
            return restored;
        } catch (RuntimeException e) {
            throw new PiiMaskingException("敏感信息还原失败", e);
        }
    }

    public Map<String, String> snapshot() {
        return Map.copyOf(placeholderToOriginal);
    }

    /**
     * 流式回答的增量还原器：占位符可能被拆到多个 chunk，必须持有可能是占位符前缀的尾部，等下一块到齐再输出。
     */
    public StreamingRestorer streamingRestorer() {
        return new StreamingRestorer(this);
    }

    private String replace(String text, Pattern pattern, PiiType type, Predicate<String> acceptor) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder result = new StringBuilder(text.length());
        int last = 0;
        boolean changed = false;
        while (matcher.find()) {
            String value = matcher.group();
            if (acceptor != null && !acceptor.test(value)) {
                continue;
            }
            result.append(text, last, matcher.start()).append(placeholderFor(type, value));
            last = matcher.end();
            changed = true;
        }
        if (!changed) {
            return text;
        }
        return result.append(text, last, text.length()).toString();
    }

    private String placeholderFor(PiiType type, String original) {
        String existing = originalToPlaceholder.get(original);
        if (existing != null) {
            return existing;
        }
        // 循环递增直到不冲突，兼容从确认单恢复的上下文继续追加新占位符
        while (true) {
            int index = counters.merge(type, 1, Integer::sum);
            String placeholder = "__PII_" + type.name() + "_" + index + "__";
            if (!placeholderToOriginal.containsKey(placeholder)) {
                placeholderToOriginal.put(placeholder, original);
                originalToPlaceholder.put(original, placeholder);
                return placeholder;
            }
        }
    }

    /** Luhn 校验：银行卡号应满足，普通雪花 ID/订单号通常不满足。 */
    private static boolean isLuhnValid(String value) {
        int sum = 0;
        boolean doubleDigit = false;
        for (int i = value.length() - 1; i >= 0; i--) {
            int digit = value.charAt(i) - '0';
            if (doubleDigit) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }

    public static final class StreamingRestorer {

        private final PiiMaskingContext context;

        private final StringBuilder buffer = new StringBuilder();

        private StreamingRestorer(PiiMaskingContext context) {
            this.context = context;
        }

        /** 追加一块模型文本，返回已经可以安全输出的部分（不含未闭合的占位符前缀）。 */
        public String append(String chunk) {
            if (chunk != null && !chunk.isEmpty()) {
                buffer.append(chunk);
            }
            int hold = holdLength(buffer);
            int safeLength = buffer.length() - hold;
            if (safeLength <= 0) {
                return "";
            }
            String safe = buffer.substring(0, safeLength);
            buffer.delete(0, safeLength);
            return context.restore(safe);
        }

        /** 流结束时调用：输出剩余缓冲并还原完整占位符。 */
        public String flush() {
            String remaining = buffer.toString();
            buffer.setLength(0);
            return context.restore(remaining);
        }

        private int holdLength(CharSequence text) {
            // 工具结果在流式过程中可能新增占位符，必须读取实时映射而不是构造时的快照
            int maxPlaceholderLength = 0;
            for (String placeholder : context.placeholderToOriginal.keySet()) {
                maxPlaceholderLength = Math.max(maxPlaceholderLength, placeholder.length());
            }
            int max = Math.min(maxPlaceholderLength - 1, text.length());
            for (int length = max; length > 0; length--) {
                String suffix = text.subSequence(text.length() - length, text.length()).toString();
                for (String placeholder : context.placeholderToOriginal.keySet()) {
                    if (placeholder.startsWith(suffix)) {
                        return length;
                    }
                }
            }
            return 0;
        }
    }
}
