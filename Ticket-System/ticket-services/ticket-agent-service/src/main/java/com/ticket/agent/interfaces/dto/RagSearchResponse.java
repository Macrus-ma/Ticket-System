package com.ticket.agent.interfaces.dto;

import java.util.List;

/**
 * 混合检索调试结果（RAG v2）：返回检索模式与每个片段的分数明细，便于线上排查“为什么召回了这条”。
 *
 * @param mode    KEYWORD / HYBRID
 * @param query   原始查询
 * @param results 命中片段
 */
public record RagSearchResponse(String mode, String query, List<Chunk> results) {

    /**
     * @param title            片段标题
     * @param source           来源文件
     * @param score            最终排序分
     * @param coverage         查询词覆盖率
     * @param vectorSimilarity 向量余弦相似度
     * @param rrfScore         RRF 融合分
     * @param content          片段正文（截断）
     */
    public record Chunk(String title, String source, double score, double coverage,
                        double vectorSimilarity, double rrfScore, String content) {
    }
}
