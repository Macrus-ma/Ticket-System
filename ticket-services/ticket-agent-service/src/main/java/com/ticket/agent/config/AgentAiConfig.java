package com.ticket.agent.config;

import com.ticket.agent.ai.AiToolRoundAdvisor;
import com.ticket.agent.ai.TracingToolCallingManager;
import com.ticket.agent.repository.OperationLogRepository;
import com.ticket.agent.service.impl.AiRoundRecorder;
import com.ticket.agent.tool.ToolAuditRecorder;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallingManager;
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
    /**
     * 工具管理器：保留 Spring AI 内置的工具确认（按 @Tool.requiresConfirmation 元数据暂停）
     * 与工具执行逻辑，用装饰器补每轮工具轨迹；轮次预算由 {@link AiToolRoundAdvisor} 在模型调用前控制，
     * 因此关闭内置的按次数量上限，避免两套预算互相截断。
     */
    @Bean
    public ToolCallingManager toolCallingManager(AiRoundRecorder aiRoundRecorder) {
        ToolCallingManager delegate = DefaultToolCallingManager.builder().
                observationRegistry(ObservationRegistry.NOOP).
                unlimitedCallsPerTool().
                unlimitedTotalToolCalls().
                toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata()).
                build();
        return new TracingToolCallingManager(delegate, aiRoundRecorder);
    }

    /** 轮次上限与模型轮次轨迹顾问，必须排在 ToolCallingAdvisor 内层，才能看到每一轮模型调用。 */
    @Bean
    public AiToolRoundAdvisor aiToolRoundAdvisor(AiRoundRecorder aiRoundRecorder) {
        return new AiToolRoundAdvisor(aiRoundRecorder);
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

    /**
     * 回答裁判专用线程池。流式聊天本身运行在 agentChatExecutor 中，裁判若复用同一固定线程池
     * 会在并发请求下互相等待；虚拟线程只承载一次短 HTTP 校验，按请求数弹性伸缩。
     */
    @Bean(destroyMethod = "shutdown")
    public ExecutorService answerJudgeExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    /** embedding 查询超时隔离：超时后取消等待，不阻塞聊天主线程。 */
    @Bean(destroyMethod = "shutdown")
    public ExecutorService embeddingQueryExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
