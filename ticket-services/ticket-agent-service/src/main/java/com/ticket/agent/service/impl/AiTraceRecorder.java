package com.ticket.agent.service.impl;

import com.ticket.agent.dto.TokenUsage;
import com.ticket.agent.entity.AiTrace;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.repository.AiTraceRepository;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * 调用链路记录器。观测失败不能影响主流程，因此这里吞掉落库异常并只记日志。
 */
@Service
@RequiredArgsConstructor
public class AiTraceRecorder {

    private static final Logger log = LoggerFactory.getLogger(AiTraceRecorder.class);

    private static final int MAX_ERROR_LENGTH = 500;

    private final AiTraceRepository aiTraceRepository;

    private final AiCostCalculator aiCostCalculator;

    public void record(String traceId, String conversationId, Long userId, String model, AssistantType type,
                       TokenUsage usage, long latencyMs, boolean success, String errorMessage) {
        try {
            int latency = (int) Math.min(Math.max(latencyMs, 0L), Integer.MAX_VALUE);
            AiTrace trace = new AiTrace(
                    SnowflakeIdGenerator.getInstance().nextId(),
                    Objects.toString(traceId, ""),
                    Objects.toString(conversationId, ""),
                    userId,
                    Objects.toString(model, ""),
                    type.getCode(),
                    usage.promptTokens(),
                    usage.completionTokens(),
                    usage.totalTokens(),
                    latency,
                    aiCostCalculator.estimate(model, usage),
                    success ? 1 : 0,
                    truncate(errorMessage),
                    null);
            aiTraceRepository.save(trace);
        } catch (RuntimeException e) {
            // 链路记录是旁路观测：落库失败绝不能反向影响聊天主流程，所以这里吞掉只记日志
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
