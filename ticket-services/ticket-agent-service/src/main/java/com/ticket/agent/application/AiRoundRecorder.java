package com.ticket.agent.application;

import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.agent.infrastructure.ai.AiCallContext;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.core.util.TraceUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * AI 工具轮次轨迹记录器。落点是已有的 d_operation_log：
 * 该表已有 traceId、userId、create_time 与索引，模型/人工排查能沿同一条链路检索，
 * 不为此新增表或迁移 d_ai_trace。所有写入都吞掉异常，观测失败不影响聊天主流程。
 */
@Service
public class AiRoundRecorder {

    private static final Logger log = LoggerFactory.getLogger(AiRoundRecorder.class);

    private static final String SERVICE_NAME = "ticket-agent-service";

    private static final String LOGGER_NAME = "AiRound";

    private static final int MAX_ERROR_LENGTH = 300;

    private final OperationLogRepository operationLogRepository;

    public AiRoundRecorder(OperationLogRepository operationLogRepository) {
        this.operationLogRepository = operationLogRepository;
    }

    public void recordModelRound(AiCallContext context, int round, long costMs, int tokens,
                                 List<String> tools, String finishReason) {
        String message = "AI模型轮次 round=" + round
                + " model=" + context.modelId()
                + " chatId=" + safe(context.chatId())
                + " 耗时=" + Math.max(0L, costMs) + "ms"
                + " token=" + Math.max(0, tokens)
                + " 工具=" + joinTools(tools)
                + " 结束=" + safe(finishReason);
        save(context, "INFO", message);
    }

    public void recordModelRoundFailure(AiCallContext context, int round, long costMs, Throwable error) {
        String message = "AI模型轮次失败 round=" + round
                + " model=" + context.modelId()
                + " chatId=" + safe(context.chatId())
                + " 耗时=" + Math.max(0L, costMs) + "ms"
                + " 错误=" + shorten(error == null ? "-" : error.getClass().getSimpleName()
                + (error.getMessage() == null ? "" : ": " + error.getMessage()));
        save(context, "WARN", message);
    }

    public void recordToolRound(AiCallContext context, int round, long costMs, int tokens,
                                List<String> tools, String outcome) {
        String message = "AI工具轮次 round=" + round
                + " model=" + context.modelId()
                + " chatId=" + safe(context.chatId())
                + " 工具=" + joinTools(tools)
                + " 耗时=" + Math.max(0L, costMs) + "ms"
                + " token=" + Math.max(0, tokens)
                + " 结果=" + safe(outcome);
        save(context, "成功".equals(outcome) ? "INFO" : "WARN", message);
    }

    private void save(AiCallContext context, String level, String message) {
        try {
            String traceId = context.traceId() == null || context.traceId().isBlank()
                    ? TraceUtils.currentTraceIdOrEmpty()
                    : context.traceId();
            operationLogRepository.save(new OperationLog(
                    SnowflakeIdGenerator.getInstance().nextId(),
                    SERVICE_NAME,
                    level,
                    LOGGER_NAME,
                    traceId,
                    context.userId(),
                    message,
                    null));
        } catch (RuntimeException e) {
            log.warn("写入 AI 轮次轨迹失败 chatId={}", context.chatId(), e);
        }
    }

    private String joinTools(List<String> tools) {
        return tools == null || tools.isEmpty() ? "-" : String.join(",", tools);
    }

    private String safe(String text) {
        return text == null || text.isBlank() ? "-" : text;
    }

    private String shorten(String text) {
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= MAX_ERROR_LENGTH ? singleLine : singleLine.substring(0, MAX_ERROR_LENGTH) + "...";
    }
}
