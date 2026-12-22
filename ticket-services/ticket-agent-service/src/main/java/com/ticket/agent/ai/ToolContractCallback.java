package com.ticket.agent.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 本地工具结果契约适配：不改变工具业务实现，把模型可见结果统一包装为 JSON。
 * 脱敏由外层 {@link PiiMaskingToolCallback} 完成，原始 PII 不进入契约文本。
 */
public final class ToolContractCallback implements ToolCallback {

    private final ToolCallback delegate;

    private final ObjectMapper objectMapper;

    public ToolContractCallback(ToolCallback delegate, ObjectMapper objectMapper) {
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
        return contract(delegate.call(toolInput));
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        return contract(delegate.call(toolInput, toolContext));
    }

    private String contract(String legacyResult) {
        String message = legacyResult == null ? "" : legacyResult;
        String tool = delegate.getToolDefinition().name();
        ToolObservation observation = ToolObservationExtractor.extract(tool, message);
        Map<String, Object> data = new LinkedHashMap<>();
        if (!observation.orderNumber().isEmpty()) {
            data.put("orderNumber", observation.orderNumber());
        }
        if (!observation.amount().isEmpty()) {
            data.put("amount", observation.amount());
        }
        if (!observation.ticketCode().isEmpty()) {
            data.put("ticketCode", observation.ticketCode());
        }
        String status = observation.outcome().name().toLowerCase(Locale.ROOT);
        Map<String, Object> contract = new LinkedHashMap<>();
        contract.put("ok", observation.outcome() == ToolObservation.Outcome.SUCCESS);
        contract.put("tool", tool);
        contract.put("status", status);
        contract.put("data", data);
        contract.put("message", message);
        contract.put("error", switch (observation.outcome()) {
            case SUCCESS -> "";
            case FAILURE -> "工具执行失败";
            case UNKNOWN -> "工具结果未知";
        });
        contract.put("constraints", List.of());
        try {
            return objectMapper.writeValueAsString(contract);
        } catch (JsonProcessingException e) {
            return message;
        }
    }
}
