package com.ticket.agent.application;

import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * 调用链路记录器。观测失败不能影响主流程，因此这里吞掉落库异常并只记日志。
 */
@Service
public class AiTraceRecorder {

    private static final Logger log = LoggerFactory.getLogger(AiTraceRecorder.class);

    private static final int MAX_ERROR_LENGTH = 500;

    private final AiTraceRepository aiTraceRepository;

    public AiTraceRecorder(AiTraceRepository aiTraceRepository) {
        this.aiTraceRepository = aiTraceRepository;
    }

    public void record(String traceId, String conversationId, Long userId, String model, AssistantType type,
                       TokenUsage usage, long latencyMs, boolean success, String errorMessage) {
        try {
            int latency = (int) Math.min(Math.max(latencyMs, 0L), Integer.MAX_VALUE);
            AiTrace trace = new AiTrace(
                    SnowflakeIdGenerator.getInstance().nextId(),
                    traceId == null ? "" : traceId,
                    conversationId == null ? "" : conversationId,
                    userId,
                    model == null ? "" : model,
                    type.getCode(),
                    usage.promptTokens(),
                    usage.completionTokens(),
                    usage.totalTokens(),
                    latency,
                    BigDecimal.ZERO,
                    success ? 1 : 0,
                    truncate(errorMessage),
                    null);
            aiTraceRepository.save(trace);
        } catch (Exception e) {
            log.warn("写入 AI 调用链路失败 conversationId={}", conversationId, e);
        }
    }

    private String truncate(String errorMessage) {
        if (errorMessage == null || errorMessage.isBlank()) {
            return "";
        }
        String singleLine = errorMessage.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= MAX_ERROR_LENGTH ? singleLine : singleLine.substring(0, MAX_ERROR_LENGTH);
    }
}
