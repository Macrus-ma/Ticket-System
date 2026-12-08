package com.ticket.agent.infrastructure.config;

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
