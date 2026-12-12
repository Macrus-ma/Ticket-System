package com.ticket.mcp.infrastructure.config;

import com.ticket.mcp.infrastructure.tool.OpsMcpTools;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 把 @Tool 方法注册为 ToolCallbackProvider。
 * MCP Server 自动配置会收集容器中的 ToolCallbackProvider，转换成 MCP 工具规格并通过 /mcp 暴露。
 */
@Configuration
public class McpToolConfig {

    @Bean
    public ToolCallbackProvider ticketMcpToolCallbackProvider(OpsMcpTools opsMcpTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(opsMcpTools)
                .build();
    }
}
