package com.ticket.agent.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从工具返回的中文文本中保守抽取工具观测。
 * <p>
 * 工具约定以中文可读文本返回结果，这里只依据明确的标签、固定前缀和失败字样做确定性判断，
 * 不依赖模型、不抛异常；抽取不到的字段保留为空字符串。订单号与票码分别按各自标签和前缀抽取，
 * 并在取值时互斥校验，避免把订单号误当成票码或反之。
 * </p>
 */
public final class ToolObservationExtractor {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Pattern TOOL_NAME_PREFIX = Pattern.compile("^\\s*工具\\s+(\\S+)\\s+返回[：:]");

    private static final Pattern ORDER_NUMBER_LABEL = Pattern.compile(
            "订单号\\s*(?:[：:]\\s*|\\s+)([A-Za-z0-9]+(?:[-_][A-Za-z0-9]+)*)");

    private static final Pattern ORDER_NUMBER_PREFIX = Pattern.compile(
            "(?<![A-Za-z0-9-])(ORD-[A-Za-z0-9]+(?:[-_][A-Za-z0-9]+)*)");

    private static final Pattern TICKET_CODE_LABEL = Pattern.compile(
            "票码\\s*(?:[：:]\\s*|\\s+)([A-Za-z0-9]+(?:[-_][A-Za-z0-9]+)*)");

    private static final Pattern TICKET_CODE_PREFIX = Pattern.compile(
            "(?<![A-Za-z0-9-])(TKT-[A-Za-z0-9]+(?:[-_][A-Za-z0-9]+)*)");

    /** 金额标签按业务语义优先级排列：订单总额优先于单张票价，预计退款优先于其他金额标签 */
    private static final List<Pattern> AMOUNT_PATTERNS = List.of(
            Pattern.compile("总金额\\s*(?:[：:]\\s*|\\s+)(\\d+(?:\\.\\d+)?)"),
            Pattern.compile("预计退款\\s*(?:[：:]\\s*|\\s+)(\\d+(?:\\.\\d+)?)"),
            Pattern.compile("(?<!总)金额\\s*(?:[：:]\\s*|\\s+)(\\d+(?:\\.\\d+)?)"),
            Pattern.compile("票价\\s*(?:[：:]\\s*|\\s+)(\\d+(?:\\.\\d+)?)"));

    private ToolObservationExtractor() {
    }

    /**
     * 从一次工具返回文本中抽取观测。
     *
     * @param toolName     工具名，优先使用调用方传入的名称；为空时尝试读取“工具 X 返回：”格式
     * @param responseText 工具返回给模型的原始文本
     * @return 工具观测，字段为 null 时规范为空字符串；响应为空或空白时状态为 {@link ToolObservation.Outcome#UNKNOWN}
     */
    public static ToolObservation extract(String toolName, String responseText) {
        if (responseText == null || responseText.isBlank()) {
            return new ToolObservation(resolveToolName(toolName, responseText), ToolObservation.Outcome.UNKNOWN,
                    "", "", "");
        }
        ToolObservation contract = extractContract(toolName, responseText);
        if (contract != null) {
            return contract;
        }
        ToolObservation.Outcome outcome = resolveOutcome(responseText);
        return new ToolObservation(resolveToolName(toolName, responseText), outcome,
                extractOrderNumber(responseText),
                extractAmount(responseText),
                extractTicketCode(responseText));
    }

    private static ToolObservation extractContract(String toolName, String responseText) {
        String trimmed = responseText.trim();
        if (!trimmed.startsWith("{")) {
            return null;
        }
        try {
            JsonNode root = JSON.readTree(trimmed);
            if (root == null || !root.isObject() || !root.has("tool") || !root.has("status")
                    || !root.has("message")) {
                return null;
            }
            String resolvedTool = toolName == null || toolName.isBlank()
                    ? text(root.get("tool")) : toolName;
            JsonNode data = root.get("data");
            String message = text(root.get("message"));
            String outcomeText = text(root.get("status")).toLowerCase(Locale.ROOT);
            ToolObservation.Outcome outcome = switch (outcomeText) {
                case "success" -> ToolObservation.Outcome.SUCCESS;
                case "failure" -> ToolObservation.Outcome.FAILURE;
                case "unknown" -> ToolObservation.Outcome.UNKNOWN;
                default -> resolveOutcome(message);
            };
            String orderNumber = data == null || !data.isObject() ? "" : text(data.get("orderNumber"));
            String amount = data == null || !data.isObject() ? "" : text(data.get("amount"));
            String ticketCode = data == null || !data.isObject() ? "" : text(data.get("ticketCode"));
            if (orderNumber.isEmpty()) {
                orderNumber = extractOrderNumber(message);
            }
            if (amount.isEmpty()) {
                amount = extractAmount(message);
            }
            if (ticketCode.isEmpty()) {
                ticketCode = extractTicketCode(message);
            }
            return new ToolObservation(resolvedTool, outcome, orderNumber, amount, ticketCode);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? "" : node.asText("");
    }

    private static ToolObservation.Outcome resolveOutcome(String responseText) {
        if (responseText.contains("失败")) {
            return ToolObservation.Outcome.FAILURE;
        }
        if (responseText.contains("结果未知") || responseText.contains("状态未知")) {
            return ToolObservation.Outcome.UNKNOWN;
        }
        return ToolObservation.Outcome.SUCCESS;
    }

    private static String resolveToolName(String toolName, String responseText) {
        if (toolName != null && !toolName.isBlank()) {
            return toolName;
        }
        if (responseText == null) {
            return "";
        }
        Matcher matcher = TOOL_NAME_PREFIX.matcher(responseText);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static String extractOrderNumber(String responseText) {
        String labeled = firstGroup(ORDER_NUMBER_LABEL, responseText);
        if (isOrderNumber(labeled)) {
            return labeled;
        }
        String prefixed = firstGroup(ORDER_NUMBER_PREFIX, responseText);
        return isOrderNumber(prefixed) ? prefixed : "";
    }

    private static String extractTicketCode(String responseText) {
        String labeled = firstGroup(TICKET_CODE_LABEL, responseText);
        if (isTicketCode(labeled)) {
            return labeled;
        }
        String prefixed = firstGroup(TICKET_CODE_PREFIX, responseText);
        return isTicketCode(prefixed) ? prefixed : "";
    }

    private static String extractAmount(String responseText) {
        for (Pattern pattern : AMOUNT_PATTERNS) {
            String amount = firstGroup(pattern, responseText);
            if (!amount.isEmpty()) {
                return amount;
            }
        }
        return "";
    }

    private static boolean isOrderNumber(String value) {
        return !value.isEmpty() && !value.startsWith("TKT");
    }

    private static boolean isTicketCode(String value) {
        return !value.isEmpty() && !value.startsWith("ORD-");
    }

    private static String firstGroup(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : "";
    }
}
