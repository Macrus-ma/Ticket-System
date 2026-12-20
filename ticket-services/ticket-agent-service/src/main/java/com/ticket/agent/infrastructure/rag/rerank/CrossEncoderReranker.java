package com.ticket.agent.infrastructure.rag.rerank;

import java.util.List;

/**
 * Cross-encoder 重排器：对 (query, document) 成对打分，分数越大表示文档与查询越相关。
 * <p>
 * 与双塔向量召回不同，cross-encoder 把查询和文档拼接后一起送入模型，精度更高但无法预计算，
 * 适合对少量候选做重排。实现必须线程安全；加载或推理失败统一抛出 {@link CrossEncoderException}，
 * 上层捕获后即可回退到原有排序，而不会让检索整体失败。
 * </p>
 */
public interface CrossEncoderReranker {

    /**
     * 对单个查询-文档对打分。
     *
     * @param query    查询文本，不能为 {@code null}
     * @param document 文档文本，不能为 {@code null}
     * @return 相关性分数（模型原始 logits，越大越相关）
     * @throws CrossEncoderException 推理失败
     */
    float score(String query, String document);

    /**
     * 对同一查询下的一批文档打分，返回顺序与入参一致。
     *
     * @param query     查询文本，不能为 {@code null}
     * @param documents 文档列表，元素不能为 {@code null}；空列表返回空数组
     * @return 与 {@code documents} 等长、顺序一致的相关性分数（模型原始 logits）
     * @throws CrossEncoderException 推理失败
     */
    float[] scoreBatch(String query, List<String> documents);
}
