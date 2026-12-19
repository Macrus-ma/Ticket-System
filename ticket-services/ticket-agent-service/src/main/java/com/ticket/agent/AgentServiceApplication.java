package com.ticket.agent;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * AI 助手服务启动类（含内置 MCP 工具服务）。扫描 com.ticket.common 是为了复用框架层的统一响应、traceId、异常处理与 MyBatis 插件；
 * Feign 只允许调用 ticket-api 中已定义的契约接口。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.agent", "com.ticket.mcp", "com.ticket.common"})
@EnableFeignClients(basePackages = "com.ticket.api")
@MapperScan("com.ticket.agent.infrastructure.persistence.mapper")
public class AgentServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentServiceApplication.class, args);
    }
}
