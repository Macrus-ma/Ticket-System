package com.ticket.agent.application;

import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.agent.domain.repository.ChatSessionRepository;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.mcp.McpToolCatalog;
import com.ticket.agent.infrastructure.rag.ElasticsearchKnowledgeStore;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeVersionManager;
import com.ticket.agent.interfaces.dto.ConversationStatResponse;
import com.ticket.agent.interfaces.dto.RagStatusResponse;
import com.ticket.agent.interfaces.dto.TodayStatsResponse;
import com.ticket.agent.interfaces.dto.TraceResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 可观测查询用例：今日汇总、最近链路、会话维度统计。
 */
@Service
@RequiredArgsConstructor
public class ObservabilityServiceImpl implements ObservabilityService {

    private static final Logger log = LoggerFactory.getLogger(ObservabilityServiceImpl.class);

    private static final int TRACE_DEFAULT_LIMIT = 20;

    private static final int TRACE_MAX_LIMIT = 100;

    private static final int CONVERSATION_LIMIT = 20;

    private final AiTraceRepository aiTraceRepository;

    private final ChatSessionRepository chatSessionRepository;
    private final McpToolCatalog mcpToolCatalog;

    private final HybridRetriever hybridRetriever;

    private final KnowledgeVersionManager knowledgeVersionManager;

    private final ElasticsearchKnowledgeStore elasticsearchKnowledgeStore;

    private final AgentAiProperties agentAiProperties;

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

    @Override
    public RagStatusResponse ragStatus() {
        KnowledgeVersionManager.ActiveKnowledge active = knowledgeVersionManager.current();
        boolean esConfigured = elasticsearchKnowledgeStore.isEnabled();
        Boolean esIndexReady = null;
        if (esConfigured && active.indexName() != null) {
            try {
                esIndexReady = elasticsearchKnowledgeStore.indexExists(active.indexName());
            } catch (RuntimeException e) {
                log.warn("查询 active 知识库索引是否存在失败 index={}", active.indexName(), e);
                esIndexReady = false;
            }
        }
        AgentAiProperties.CrossEncoderSpec reranker = agentAiProperties.getRag().getCrossEncoder();
        return new RagStatusResponse(esConfigured, active.versionId(), active.versionNo(), active.indexName(),
                KnowledgeVersion.INDEX_MAPPING_VERSION, esIndexReady,
                agentAiProperties.getRag().getRetrievalMode(), reranker.isEnabled(),
                hybridRetriever.isCrossEncoderActive(), reranker.getModelPath(), reranker.getTokenizerPath());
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
