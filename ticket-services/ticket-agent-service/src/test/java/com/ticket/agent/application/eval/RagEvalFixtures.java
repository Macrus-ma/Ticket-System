package com.ticket.agent.application.eval;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeVectorIndex;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;

/**
 * 评测夹具：用指定 embedding 构建「已灌库的混合检索器 + 知识库」，供本地哈希与真实 embedding 两种基线复用。
 * 只拼装、不启动 Spring，保持与 {@link RagBaselineEvalTest} 相同的离线口径。
 */
final class RagEvalFixtures {

    private RagEvalFixtures() {
    }

    record Assembly(HybridRetriever retriever, KnowledgeBase knowledgeBase) {
    }

    static Assembly assemble(EmbeddingModel embedding, AgentAiProperties properties) {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        KnowledgeVectorIndex index = new KnowledgeVectorIndex(knowledgeBase,
                SimpleVectorStore.builder(embedding).build(), properties);
        index.buildIndex();
        return new Assembly(new HybridRetriever(knowledgeBase, index, properties), knowledgeBase);
    }
}
