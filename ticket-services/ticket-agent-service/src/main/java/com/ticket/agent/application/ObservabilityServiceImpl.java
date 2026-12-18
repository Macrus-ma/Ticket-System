package com.ticket.agent.application;

import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.agent.domain.repository.ChatSessionRepository;
import com.ticket.agent.infrastructure.mcp.McpToolCatalog;
import com.ticket.agent.interfaces.dto.ConversationStatResponse;
import com.ticket.agent.interfaces.dto.TodayStatsResponse;
import com.ticket.agent.interfaces.dto.TraceResponse;
import com.ticket.agent.application.ObservabilityService;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 可观测查询用例：今日汇总、最近链路、会话维度统计。
 */
@Service
public class ObservabilityServiceImpl implements ObservabilityService {

    private static final int TRACE_DEFAULT_LIMIT = 20;

    private static final int TRACE_MAX_LIMIT = 100;

    private static final int CONVERSATION_LIMIT = 20;

    private final AiTraceRepository aiTraceRepository;

    private final ChatSessionRepository chatSessionRepository;
    private final McpToolCatalog mcpToolCatalog;

    public ObservabilityServiceImpl(AiTraceRepository aiTraceRepository, ChatSessionRepository chatSessionRepository,
                                    McpToolCatalog mcpToolCatalog) {
        this.aiTraceRepository = aiTraceRepository;
        this.chatSessionRepository = chatSessionRepository;
        this.mcpToolCatalog = mcpToolCatalog;
    }

    @Override
    public TodayStatsResponse today() {
        AiTraceTodayStats stats = aiTraceRepository.todayStats(LocalDate.now().atStartOfDay());
        double successRate = stats.totalCalls() == 0 ? 0D : (double) stats.successCalls() / stats.totalCalls();
        return new TodayStatsResponse(stats.totalCalls(), stats.successCalls(),
                round(successRate), round(stats.avgLatencyMs()), stats.totalTokens());
    }

    @Override
    public List<TraceResponse> traces(Integer limit) {
        int safeLimit = limit == null ? TRACE_DEFAULT_LIMIT : Math.max(1, Math.min(limit, TRACE_MAX_LIMIT));
        return aiTraceRepository.listLatest(safeLimit).stream().map(this::toTraceResponse).toList();
    }

    @Override
    public List<ConversationStatResponse> conversations() {
        return chatSessionRepository.listConversationStats(CONVERSATION_LIMIT).stream().
                map(stat -> new ConversationStatResponse(stat.chatId(), stat.type(), stat.title(),
                        stat.messageCount(), stat.lastTime())).
                toList();
    }

    @Override
    public Map<String, Object> mcpStatus() {
        return mcpToolCatalog.status();
    }

    private TraceResponse toTraceResponse(AiTrace trace) {
        return new TraceResponse(trace.traceId(), trace.conversationId(), trace.model(), trace.requestType(),
                trace.promptTokens(), trace.completionTokens(), trace.totalTokens(), trace.latencyMs(),
                trace.success() == 1, trace.errorMessage(), trace.createTime());
    }

    private double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }
}
