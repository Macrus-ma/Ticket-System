package com.ticket.mcp;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * MCP 工具服务启动类。通过 spring-ai-starter-mcp-server-webmvc 以 Streamable HTTP 暴露运维工具。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.mcp", "com.ticket.common"})
@MapperScan("com.ticket.mcp.infrastructure.persistence.mapper")
public class McpServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(McpServerApplication.class, args);
    }
}
