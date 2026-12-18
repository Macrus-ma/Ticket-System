package com.ticket.agent.application;

import com.ticket.agent.infrastructure.ai.AiModelRegistry;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.RagResult;
import com.ticket.agent.interfaces.dto.ModelInfoResponse;
import com.ticket.agent.interfaces.dto.RagSearchResponse;
import com.ticket.agent.application.RagService;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * 检索与模型能力的只读查询：供调试接口与前端下拉框使用，不涉及会话写操作。
 */
@Service
public class RagServiceImpl implements RagService {

    private static final int CONTENT_PREVIEW_LENGTH = 200;

    private final HybridRetriever hybridRetriever;

    private final AiModelRegistry aiModelRegistry;

    public RagServiceImpl(HybridRetriever hybridRetriever, AiModelRegistry aiModelRegistry) {
        this.hybridRetriever = hybridRetriever;
        this.aiModelRegistry = aiModelRegistry;
    }

    /** 执行一次混合检索，返回模式与分数明细 */
    @Override
    public RagSearchResponse search(String query) {
        RagResult result = hybridRetriever.retrieve(query);
        List<RagSearchResponse.Chunk> chunks = result.chunks().stream().
                map(chunk -> new RagSearchResponse.Chunk(
                        chunk.chunk().title(),
                        chunk.chunk().source(),
                        round(chunk.score()),
                        round(chunk.coverage()),
                        round(chunk.vectorSimilarity()),
                        round(chunk.rrfScore()),
                        preview(chunk.chunk().content()))).
                toList();
        return new RagSearchResponse(result.mode().name(), query, chunks);
    }

    /** 可切换的模型清单 */
    @Override
    public List<ModelInfoResponse> models() {
        return aiModelRegistry.list().stream().
                map(info -> new ModelInfoResponse(info.id(), info.model(), info.defaultModel(), info.available())).
                toList();
    }

    private static String preview(String content) {
        String singleLine = Objects.toString(content, "").replaceAll("\\s+", " ").trim();
        return singleLine.length() <= CONTENT_PREVIEW_LENGTH
                ? singleLine : singleLine.substring(0, CONTENT_PREVIEW_LENGTH) + "…";
    }

    private static double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }
}
