package com.ticket.agent.infrastructure.config;

import com.ticket.agent.infrastructure.rag.ElasticsearchKnowledgeStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 知识库向量索引基础设施装配。ES 客户端按环境变量中的多节点地址构造，
 * 未配置地址时返回停用状态，不阻塞服务启动。
 */
@Configuration(proxyBeanMethods = false)
public class KnowledgeIndexConfig {

    @Bean(destroyMethod = "close")
    public ElasticsearchKnowledgeStore elasticsearchKnowledgeStore(AgentAiProperties properties) {
        return new ElasticsearchKnowledgeStore(properties);
    }
}
