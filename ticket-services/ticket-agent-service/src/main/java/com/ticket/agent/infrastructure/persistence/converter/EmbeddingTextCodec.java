package com.ticket.agent.infrastructure.persistence.converter;

import java.util.ArrayList;
import java.util.List;

/**
 * 向量在 MySQL 与内存之间的文本编码。选择逗号分隔而不是二进制：便于人工抽查片段向量是否回填成功，
 * 也避免为单个字段引入 JSON 类型处理器。
 */
public final class EmbeddingTextCodec {

    private EmbeddingTextCodec() {
    }

    public static String encode(List<Float> embedding) {
        if (embedding == null || embedding.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder(embedding.size() * 10);
        for (int i = 0; i < embedding.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(embedding.get(i));
        }
        return builder.toString();
    }

    public static List<Float> decode(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String[] parts = text.split(",");
        List<Float> embedding = new ArrayList<>(parts.length);
        for (String part : parts) {
            embedding.add(Float.parseFloat(part.trim()));
        }
        return List.copyOf(embedding);
    }
}
