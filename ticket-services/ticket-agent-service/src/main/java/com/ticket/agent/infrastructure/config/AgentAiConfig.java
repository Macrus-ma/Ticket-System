package com.ticket.agent.infrastructure.config;

import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.agent.application.tool.ToolAuditRecorder;
import com.ticket.agent.infrastructure.ai.ModelCircuitBreaker;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AI 助手基础配置。SSE 推送与模型调用放到独立线程池，避免占用 Web 容器请求线程。
 */
@Configuration
@EnableConfigurationProperties(AgentAiProperties.class)
public class AgentAiConfig {

    /**
     * 熔断器按配置装配。状态机本身是无 Spring 依赖的纯逻辑类（不含字段注入/注解装配），
     * 便于单测用假时钟直接构造。
     */
    @Bean
    public ModelCircuitBreaker modelCircuitBreaker(AgentAiProperties properties) {
        return new ModelCircuitBreaker(properties);
    }

    /** 域层审计器不标注 Spring 组件，由基础设施配置装配。 */
    @Bean
    public ToolAuditRecorder toolAuditRecorder(OperationLogRepository operationLogRepository) {
        return new ToolAuditRecorder(operationLogRepository);
    }

    @Bean(destroyMethod = "shutdown")
    public ExecutorService agentChatExecutor() {
        ThreadFactory threadFactory = new ThreadFactory() {
            private final AtomicInteger index = new AtomicInteger(1);

            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "agent-chat-" + index.getAndIncrement());
                // 守护线程随 JVM 退出，避免应用关闭时被流式任务阻塞
                thread.setDaemon(true);
                return thread;
            }
        };
        return Executors.newFixedThreadPool(4, threadFactory);
    }
}
