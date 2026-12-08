package com.ticket.mcp.infrastructure.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * 启动完成后打印 MCP Server 就绪日志与已注册工具名，便于容器日志和联调时快速确认。
 */
@Component
public class McpServerStartupLogger implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(McpServerStartupLogger.class);

    private final List<ToolCallbackProvider> toolCallbackProviders;

    public McpServerStartupLogger(List<ToolCallbackProvider> toolCallbackProviders) {
        this.toolCallbackProviders = toolCallbackProviders;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<String> toolNames = toolCallbackProviders.stream()
                .flatMap(provider -> Arrays.stream(provider.getToolCallbacks()))
                .map(callback -> callback.getToolDefinition().name())
                .sorted()
                .toList();
        log.info("MCP server started, transport=streamable-http, endpoint=/mcp, tools={}", toolNames);
    }
}
