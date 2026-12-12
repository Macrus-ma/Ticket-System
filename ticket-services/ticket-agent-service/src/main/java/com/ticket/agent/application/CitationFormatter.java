package com.ticket.agent.application;

import com.ticket.agent.domain.model.KnowledgeChunk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 答案引用溯源（纯逻辑）。
 * <p>
 * 为什么必须做：规则助手只能依据知识库回答，用户需要知道“这句话出自哪条规则”，
 * 运营也需要在答案出现问题时快速定位是哪个片段被召回。来源直接取检索结果自带的
 * {@code title/source}，不额外查库、不改 SSE 协议。
 * </p>
 */
public final class CitationFormatter {

    /** 最多展示 3 条：再多会喧宾夺主，且与规则助手默认 top-k=3 对齐 */
    private static final int MAX_SOURCES = 3;

    private CitationFormatter() {
    }

    /**
     * 去重后的来源清单，元素形如「退票时间与手续费（refund-rules.md）」。
     * 同一标题+来源只保留一次（混合检索可能从向量路与关键词路召回同一片段）。
     */
    public static List<String> sources(List<KnowledgeChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return List.of();
        }
        Map<String, String> deduplicated = new LinkedHashMap<>();
        for (KnowledgeChunk chunk : chunks) {
            if (chunk == null || chunk.title() == null || chunk.title().isBlank()) {
                continue;
            }
            String title = chunk.title().trim();
            String source = chunk.source() == null ? "" : chunk.source().trim();
            String key = title + "|" + source;
            deduplicated.putIfAbsent(key, source.isEmpty() ? title : title + "（" + source + "）");
            if (deduplicated.size() >= MAX_SOURCES) {
                break;
            }
        }
        return List.copyOf(deduplicated.values());
    }

    /**
     * 追加到答案末尾的引用块；没有来源时返回空串，调用方据此决定是否发送。
     * 格式固定为「\n\n参考来源：\n- 标题（来源）」。
     */
    public static String citationBlock(List<KnowledgeChunk> chunks) {
        List<String> sources = sources(chunks);
        if (sources.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder("\n\n参考来源：");
        for (String source : sources) {
            builder.append("\n- ").append(source);
        }
        return builder.toString();
    }

    /** 答案 + 引用块；离线降级答案与模型答案走同一入口，保证展示一致 */
    public static String appendSources(String answer, List<KnowledgeChunk> chunks) {
        String base = answer == null ? "" : answer;
        return base + citationBlock(chunks);
    }
}
