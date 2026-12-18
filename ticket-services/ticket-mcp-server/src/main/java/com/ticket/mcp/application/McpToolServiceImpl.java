package com.ticket.mcp.application;

import com.ticket.mcp.application.McpToolService;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class McpToolServiceImpl implements McpToolService {

    private final List<ToolCallbackProvider> providers;

    public McpToolServiceImpl(List<ToolCallbackProvider> providers) {
        this.providers = providers;
    }

    @Override
    public List<Map<String, String>> listTools() {
        return providers.stream().
                flatMap(provider -> Arrays.stream(provider.getToolCallbacks())).
                sorted(Comparator.comparing(callback -> callback.getToolDefinition().name())).
                map(this::toToolInfo).
                toList();
    }

    private Map<String, String> toToolInfo(ToolCallback callback) {
        Map<String, String> tool = new LinkedHashMap<>();
        tool.put("name", callback.getToolDefinition().name());
        tool.put("description", callback.getToolDefinition().description());
        return tool;
    }
}
