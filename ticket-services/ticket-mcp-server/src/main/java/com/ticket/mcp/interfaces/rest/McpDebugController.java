package com.ticket.mcp.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.mcp.application.McpToolService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 调试接口：不破坏 /mcp 协议端点，另外提供 HTTP 接口返回已注册工具名，
 * 便于没有 MCP 客户端时用 curl 联调。
 */
@RestController
public class McpDebugController {

    private final McpToolService toolService;

    public McpDebugController(McpToolService toolService) {
        this.toolService = toolService;
    }

    @GetMapping("/internal/mcp/tools")
    public Result<Map<String, Object>> listTools() {
        List<Map<String, String>> tools = toolService.listTools();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("transport", "streamable-http");
        data.put("endpoint", "/mcp");
        data.put("count", tools.size());
        data.put("tools", tools);
        return Result.ok(data);
    }

}
