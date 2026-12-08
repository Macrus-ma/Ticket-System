package com.ticket.agent.infrastructure.rag.embedding;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地哈希向量模型（离线可用的 embedding 实现）。
 * <p>
 * 为什么需要它：向量检索本身要求 embedding，但演示/本地环境往往没有 embedding Key，
 * 直接依赖远程接口会让 RAG v2 在无 Key 时完全不可用。这里用「字符 bigram/英文单词哈希到固定维度 + L2 归一化」
 * 生成确定性向量——不具备语义泛化能力，但能把「用词重合」变成余弦相似度，与关键词召回形成互补，
 * 且完全可复现、零网络依赖。生产环境把 {@code ticket.ai.embedding.provider} 切到 openai 即可换成真实语义向量。
 * </p>
 */
public final class LocalHashEmbeddingModel implements EmbeddingModel {

    private static final int MIN_TOKEN_LENGTH = 2;

    private final int dimensions;

    public LocalHashEmbeddingModel(int dimensions) {
        this.dimensions = Math.max(16, dimensions);
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> inputs = request.getInstructions();
        List<Embedding> embeddings = new ArrayList<>(inputs.size());
        for (int i = 0; i < inputs.size(); i++) {
            embeddings.add(new Embedding(embedText(inputs.get(i)), i));
        }
        return new EmbeddingResponse(embeddings);
    }

    @Override
    public float[] embed(Document document) {
        return embedText(document == null ? "" : document.getText());
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    /** 对外的可测试入口：文本 → 归一化向量 */
    public float[] embedText(String text) {
        float[] vector = new float[dimensions];
        for (String token : tokenize(text)) {
            int index = Math.floorMod(token.hashCode(), dimensions);
            vector[index] += 1.0f;
        }
        double norm = 0D;
        for (float value : vector) {
            norm += value * value;
        }
        if (norm > 0D) {
            float scale = (float) (1D / Math.sqrt(norm));
            for (int i = 0; i < vector.length; i++) {
                vector[i] *= scale;
            }
        }
        return vector;
    }

    private List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = text.toLowerCase().replaceAll("\\s+", " ").trim();
        List<String> tokens = new ArrayList<>();
        for (String word : normalized.split("[^\\p{IsHan}a-z0-9]+")) {
            if (word.length() >= MIN_TOKEN_LENGTH) {
                tokens.add(word);
            }
        }
        for (int i = 0; i + 1 < normalized.length(); i++) {
            char first = normalized.charAt(i);
            char second = normalized.charAt(i + 1);
            if (isHan(first) && isHan(second)) {
                tokens.add(normalized.substring(i, i + 2));
            }
        }
        return tokens;
    }

    private boolean isHan(char value) {
        return value >= '\u4e00' && value <= '\u9fa5';
    }
}
