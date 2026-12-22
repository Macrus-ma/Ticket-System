package com.ticket.agent.guard;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 裁判证据保真工具：优先只移除 JSON 结构空白；超预算时保留错误/约束/数字等关键行并标记省略。
 * <p>
 * 这里不解析后重写普通 JSON，也不压缩纯文本，避免数字字面量、字符串或 PII 占位符被改写。
 * </p>
 */
public final class EvidenceFidelity {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");

    private EvidenceFidelity() {
    }

    /**
     * 无损压缩 JSON 空白。非 JSON、解析失败、压缩后不变或变大时返回原文。
     */
    public static String compact(String text) {
        if (text == null || text.length() <= 2) {
            return text;
        }
        String trimmed = text.trim();
        if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) {
            return text;
        }
        String compacted = removeJsonWhitespace(text);
        if (compacted.length() >= text.length()) {
            return text;
        }
        try {
            JSON.readTree(compacted);
        } catch (JsonProcessingException e) {
            return text;
        }
        return compacted;
    }

    /**
     * 为裁判证据做优先级裁剪：JSON 契约先保留信封/数据/错误等字段再裁剪 message；
     * 普通文本按行保留错误、约束、编号和数字行，其他行按预算保留并显式标记省略。
     */
    public static String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (maxChars <= 0) {
            return "";
        }
        String normalized = compact(text);
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        JsonNode root = contractRoot(normalized);
        if (root != null) {
            String contract = truncateContract(root, normalized, maxChars);
            if (contract != null) {
                return contract;
            }
        }
        return truncateText(normalized, maxChars);
    }

    private static String removeJsonWhitespace(String text) {
        StringBuilder compacted = new StringBuilder(text.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char current = text.charAt(i);
            if (inString) {
                compacted.append(current);
                if (escaped) {
                    escaped = false;
                } else if (current == '\\') {
                    escaped = true;
                } else if (current == '"') {
                    inString = false;
                }
                continue;
            }
            if (current == '"') {
                inString = true;
                compacted.append(current);
            } else if (!Character.isWhitespace(current)) {
                compacted.append(current);
            }
        }
        return compacted.toString();
    }

    private static JsonNode contractRoot(String text) {
        try {
            JsonNode root = JSON.readTree(text);
            if (root != null && root.isObject() && root.has("tool") && root.has("status")
                    && root.has("message")) {
                return root;
            }
        } catch (JsonProcessingException e) {
            return null;
        }
        return null;
    }

    private static String truncateContract(JsonNode root, String original, int maxChars) {
        Map<String, Object> base = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!"message".equals(field.getKey())) {
                base.put(field.getKey(), field.getValue());
            }
        }
        String baseJson;
        try {
            baseJson = JSON.writeValueAsString(base);
        } catch (JsonProcessingException e) {
            return null;
        }
        int messageBudget = maxChars - baseJson.length() - 16;
        if (messageBudget < 0) {
            return null;
        }
        String message = root.path("message").asText("");
        String truncatedMessage = truncateText(message, messageBudget);
        Map<String, Object> candidate = new LinkedHashMap<>(base);
        candidate.put("message", truncatedMessage);
        try {
            String result = JSON.writeValueAsString(candidate);
            while (result.length() > maxChars && messageBudget > 0) {
                messageBudget = Math.max(0, messageBudget - Math.max(1, result.length() - maxChars));
                truncatedMessage = truncateText(message, messageBudget);
                candidate.put("message", truncatedMessage);
                result = JSON.writeValueAsString(candidate);
            }
            return result.length() <= maxChars ? result : null;
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static String truncateText(String text, int maxChars) {
        if (maxChars <= 0) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        String[] lines = text.split("\\n", -1);
        boolean[] keep = new boolean[lines.length];
        int budget = Math.max(0, maxChars - 32);
        int used = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < lines.length; i++) {
                if (pass == 0 && !isProtectedLine(lines[i])) {
                    continue;
                }
                if (pass == 1 && keep[i]) {
                    continue;
                }
                int cost = lines[i].length() + 1;
                if (used + cost <= budget) {
                    keep[i] = true;
                    used += cost;
                }
            }
        }
        StringBuilder kept = new StringBuilder();
        int omittedChars = 0;
        for (int i = 0; i < lines.length; i++) {
            if (keep[i]) {
                kept.append(lines[i]).append('\n');
            } else {
                omittedChars += lines[i].length() + 1;
            }
        }
        String result = kept.toString().stripTrailing();
        if (result.isEmpty()) {
            result = text.substring(0, Math.min(text.length(), budget));
        }
        String marker = "\n…[省略 " + omittedChars + " 字符]";
        int available = Math.max(0, maxChars - marker.length());
        if (result.length() > available) {
            result = result.substring(0, available);
        }
        return result + marker;
    }

    private static boolean isProtectedLine(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        return lower.contains("error")
                || lower.contains("失败")
                || lower.contains("错误")
                || lower.contains("异常")
                || lower.contains("约束")
                || lower.contains("必须")
                || lower.contains("禁止")
                || lower.contains("不要")
                || lower.contains("订单号")
                || lower.contains("金额")
                || lower.contains("票码")
                || lower.contains("手续费")
                || lower.contains("退款")
                || NUMBER.matcher(line).find();
    }
}
