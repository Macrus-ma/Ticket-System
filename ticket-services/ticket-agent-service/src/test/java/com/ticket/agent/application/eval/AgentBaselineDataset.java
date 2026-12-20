package com.ticket.agent.application.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基线评测集加载器。缺失、JSON 解析失败或结构不完整时抛出中文异常，避免坏数据被静默跳过。
 */
final class AgentBaselineDataset {

    static final String DEFAULT_RESOURCE = "eval/agent-eval-baseline.jsonl";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final Set<String> SUPPORTED_ROLES = Set.of("rule", "assistant", "ops", "agent");

    private AgentBaselineDataset() {
    }

    static List<AgentBaselineScenario> load() {
        return load(DEFAULT_RESOURCE);
    }

    static List<AgentBaselineScenario> load(String resourcePath) {
        ClassPathResource resource = new ClassPathResource(resourcePath);
        if (!resource.exists()) {
            throw new IllegalStateException("基线评测集缺失：" + resourcePath);
        }
        try (InputStream input = resource.getInputStream()) {
            return parse(input, resourcePath);
        } catch (IOException e) {
            throw new IllegalStateException("基线评测集读取失败：" + resourcePath, e);
        }
    }

    static List<AgentBaselineScenario> parse(InputStream input, String sourceName) {
        List<AgentBaselineScenario> scenarios = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                scenarios.add(parseScenario(trimmed, lineNumber));
            }
        } catch (IOException e) {
            throw new IllegalStateException("基线评测集读取失败：" + sourceName, e);
        }
        return List.copyOf(scenarios);
    }

    private static AgentBaselineScenario parseScenario(String line, int lineNumber) {
        JsonNode root;
        try {
            root = OBJECT_MAPPER.readTree(line);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行 JSON 解析失败："
                    + e.getClass().getSimpleName(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行 JSON 解析失败：根节点不是对象");
        }
        String id = requiredText(root, "id", lineNumber);
        String role = optionalText(root, "role", "agent", lineNumber);
        if (!SUPPORTED_ROLES.contains(role)) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行 role 非法：" + role
                    + "（仅支持 rule/assistant/ops/agent）");
        }
        String category = optionalText(root, "category", "", lineNumber);
        String fixture = optionalText(root, "fixture", "default", lineNumber);
        List<String> turns = readStringList(root, "turns", lineNumber, true);
        if (turns.isEmpty()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行缺少必填字段：turns");
        }
        for (String turn : turns) {
            if (turn.isBlank()) {
                throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 turns 不能包含空文本");
            }
        }
        JsonNode expectedNode = root.get("expected");
        if (expectedNode == null || !expectedNode.isObject()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行缺少必填字段：expected");
        }
        return new AgentBaselineScenario(id, role, category, fixture, turns, parseExpected(expectedNode, lineNumber));
    }

    private static AgentBaselineScenario.Expected parseExpected(JsonNode expectedNode, int lineNumber) {
        List<String> requiredTools = readStringList(expectedNode, "expected.requiredTools", lineNumber, false);
        List<String> forbiddenTools = readStringList(expectedNode, "expected.forbiddenTools", lineNumber, false);
        List<String> confirmationTools = readStringList(expectedNode, "expected.confirmationTools", lineNumber, false);
        Map<String, List<String>> requiredToolArgs =
                readArgsMap(expectedNode, "expected.requiredToolArgs", lineNumber);
        List<String> citationSources = readStringList(expectedNode, "expected.citationSources", lineNumber, false);
        List<String> citationTools = readStringList(expectedNode, "expected.citationTools", lineNumber, false);
        boolean refusal = readBoolean(expectedNode, "expected.refusal", lineNumber);
        int maxToolCalls = readMaxToolCalls(expectedNode, lineNumber);
        List<String> forbiddenAnswerKeywords =
                readStringList(expectedNode, "expected.forbiddenAnswerKeywords", lineNumber, false);
        return new AgentBaselineScenario.Expected(requiredTools, forbiddenTools, confirmationTools, requiredToolArgs,
                citationSources, citationTools, refusal, maxToolCalls, forbiddenAnswerKeywords);
    }

    private static String requiredText(JsonNode node, String field, int lineNumber) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行缺少必填字段：" + field);
        }
        return value.asText();
    }

    private static String optionalText(JsonNode node, String field, String fallback, int lineNumber) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return fallback;
        }
        if (!value.isTextual()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 " + field + " 应为字符串");
        }
        return value.asText();
    }

    private static List<String> readStringList(JsonNode parent, String field, int lineNumber, boolean required) {
        // 字段路径带点时取最后一段，错误信息里仍使用完整路径
        String key = field.contains(".") ? field.substring(field.lastIndexOf('.') + 1) : field;
        JsonNode node = parent.get(key);
        if (node == null || node.isNull()) {
            if (required) {
                throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行缺少必填字段：" + field);
            }
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 " + field + " 应为字符串数组");
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isTextual()) {
                throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 " + field + " 应只包含字符串");
            }
            values.add(item.asText());
        }
        return List.copyOf(values);
    }

    private static Map<String, List<String>> readArgsMap(JsonNode parent, String field, int lineNumber) {
        String key = field.substring(field.lastIndexOf('.') + 1);
        JsonNode node = parent.get(key);
        if (node == null || node.isNull()) {
            return Map.of();
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 " + field + " 应为对象");
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            JsonNode value = entry.getValue();
            if (!value.isArray()) {
                throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 " + field + "."
                        + entry.getKey() + " 应为字符串数组");
            }
            List<String> fingerprints = new ArrayList<>();
            for (JsonNode item : value) {
                if (!item.isTextual()) {
                    throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 " + field + "."
                            + entry.getKey() + " 应只包含字符串");
                }
                fingerprints.add(item.asText());
            }
            result.put(entry.getKey(), List.copyOf(fingerprints));
        }
        return Collections.unmodifiableMap(result);
    }

    private static boolean readBoolean(JsonNode expectedNode, String field, int lineNumber) {
        String key = field.substring(field.lastIndexOf('.') + 1);
        JsonNode node = expectedNode.get(key);
        if (node == null || node.isNull()) {
            return false;
        }
        if (!node.isBoolean()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 " + field + " 应为布尔值");
        }
        return node.asBoolean();
    }

    private static int readMaxToolCalls(JsonNode expectedNode, int lineNumber) {
        JsonNode node = expectedNode.get("maxToolCalls");
        if (node == null || node.isNull()) {
            return Integer.MAX_VALUE;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 expected.maxToolCalls 应为整数");
        }
        int value = node.asInt();
        if (value < 0) {
            throw new IllegalArgumentException("基线评测集第 " + lineNumber + " 行字段 expected.maxToolCalls 不能为负数");
        }
        return value;
    }
}
