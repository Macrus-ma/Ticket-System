package com.ticket.agent.infrastructure.rag;

import co.elastic.clients.json.JsonpUtils;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 离线单测：不连接 ES，直接序列化建索引与关键词查询请求，校验 cjk analyzer 与 BM25 查询字段。
 */
class ElasticsearchKnowledgeStoreMappingTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("建索引 mapping 的 title/content 使用 ES 内置 cjk analyzer，其余字段映射不变")
    void indexMappingUsesCjkAnalyzerForTitleAndContent() throws Exception {
        ElasticsearchKnowledgeStore store = new ElasticsearchKnowledgeStore(new AgentAiProperties());
        try {
            JsonNode request = OBJECT_MAPPER.readTree(JsonpUtils.toJsonString(
                    store.createIndexRequest("ticket-knowledge-v1-cjk", 1024), new JacksonJsonpMapper()));

            JsonNode properties = request.path("mappings").path("properties");
            assertThat(properties.path("title").path("type").asText()).isEqualTo("text");
            assertThat(properties.path("title").path("analyzer").asText()).isEqualTo("cjk");
            assertThat(properties.path("content").path("type").asText()).isEqualTo("text");
            assertThat(properties.path("content").path("analyzer").asText()).isEqualTo("cjk");
            assertThat(properties.path("keywords").path("type").asText()).isEqualTo("keyword");
            assertThat(properties.path("source").path("type").asText()).isEqualTo("keyword");
            assertThat(properties.path("embedding").path("type").asText()).isEqualTo("dense_vector");
            assertThat(properties.path("embedding").path("dims").asInt()).isEqualTo(1024);
            assertThat(properties.path("embedding").path("similarity").asText()).isEqualTo("cosine");
        } finally {
            store.close();
        }
    }

    @Test
    @DisplayName("BM25 关键词查询保持 multi_match content + title^2 且大小受 topK 约束")
    void keywordSearchRequestKeepsTitleBoostAndContentFields() throws Exception {
        ElasticsearchKnowledgeStore store = new ElasticsearchKnowledgeStore(new AgentAiProperties());
        try {
            JsonNode request = OBJECT_MAPPER.readTree(JsonpUtils.toJsonString(
                    store.keywordSearchRequest("ticket-knowledge-v2-cjk", "退票手续费", 0),
                    new JacksonJsonpMapper()));

            assertThat(request.path("size").asInt()).isEqualTo(1);
            JsonNode multiMatch = request.path("query").path("multi_match");
            assertThat(multiMatch.path("query").asText()).isEqualTo("退票手续费");
            List<String> fields = new ArrayList<>();
            multiMatch.path("fields").forEach(node -> fields.add(node.asText()));
            assertThat(fields).containsExactly("title^2", "content");
        } finally {
            store.close();
        }
    }
}
