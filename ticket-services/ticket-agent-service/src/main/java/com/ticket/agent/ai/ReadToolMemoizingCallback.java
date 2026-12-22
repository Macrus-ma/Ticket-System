package com.ticket.agent.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.ArrayList;
import java.util.List;

/**
 * 只读工具结果复用：同一模型调用上下文中，工具名和规范化参数相同的重复调用只执行一次。
 * <p>
 * 缓存跟随 {@link AiCallContext}，不跨用户、不跨会话；写工具执行后由调用链清空，避免读到操作前旧数据。
 * </p>
 */
public final class ReadToolMemoizingCallback implements ToolCallback {

    private final ToolCallback delegate;

    private final ObjectMapper objectMapper;

    public ReadToolMemoizingCallback(ToolCallback delegate, ObjectMapper objectMapper) {
        this.delegate = delegate;
        this.objectMapper = objectMapper;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return delegate.call(toolInput);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        AiCallContext context = AiCallContext.from(toolContext);
        if (context == null) {
            return delegate.call(toolInput, toolContext);
        }
        String key = delegate.getToolDefinition().name() + "|" + canonicalInput(toolInput);
        return context.readToolResult(key, () -> delegate.call(toolInput, toolContext));
    }

    private String canonicalInput(String toolInput) {
        String input = toolInput == null ? "" : toolInput.trim();
        if (input.isEmpty()) {
            return "";
        }
        try {
            return objectMapper.writeValueAsString(canonicalize(objectMapper.readTree(input)));
        } catch (JsonProcessingException e) {
            return input;
        }
    }

    private JsonNode canonicalize(JsonNode node) {
        if (node.isObject()) {
            ObjectNode sorted = objectMapper.createObjectNode();
            List<String> fieldNames = new ArrayList<>();
            node.fieldNames().forEachRemaining(fieldNames::add);
            fieldNames.sort(String::compareTo);
            for (String fieldName : fieldNames) {
                sorted.set(fieldName, canonicalize(node.get(fieldName)));
            }
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode array = objectMapper.createArrayNode();
            node.forEach(child -> array.add(canonicalize(child)));
            return array;
        }
        return node;
    }
}
