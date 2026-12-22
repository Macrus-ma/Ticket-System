package com.ticket.agent.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentConfigurationParityTest {

    private static final Path DOCKER = Files.isDirectory(Path.of("docker"))
            ? Path.of("docker") : Path.of("../../docker");

    @Test
    void nacosMirrorsAllTuningPropertiesIncludingPlaceholders() {
        Properties local = load(new ClassPathResource("application.yml"));
        Properties remote = load(new FileSystemResource(DOCKER.resolve("nacos/config/ticket-agent-service.yml")));

        // 模型清单包含密钥，Spring 绑定列表时会整体替换，因此整份清单留在本地。
        Set<String> credentials = Set.of("ticket.ai.embedding.api-key",
                "ticket.ai.knowledge.elasticsearch-username", "ticket.ai.knowledge.elasticsearch-password");
        Set<String> tuningKeys = new HashSet<>(local.stringPropertyNames());
        tuningKeys.removeIf(key -> !key.startsWith("ticket.ai.")
                || key.startsWith("ticket.ai.models[") || credentials.contains(key));
        assertEquals(tuningKeys, remote.stringPropertyNames());
        for (String key : tuningKeys) {
            assertEquals(local.getProperty(key), remote.getProperty(key), key);
        }
        assertEquals("${RAG_GUARD_MIN_COVERAGE:0.036}", remote.getProperty("ticket.ai.guard.min-coverage"));
        assertEquals("${RAG_GUARD_MIN_VECTOR_SIMILARITY:0.47}",
                remote.getProperty("ticket.ai.guard.min-vector-similarity"));
        assertEquals("0.45", remote.getProperty("ticket.ai.rag.coverage-weight"));
    }

    @Test
    void composePassesThroughGuardAndRetrievalOverridesWithoutInjectingDefaults() {
        Properties compose = load(new FileSystemResource(DOCKER.resolve("docker-compose.yml")));
        for (String variable : Set.of("RAG_GUARD_MIN_COVERAGE", "RAG_GUARD_MIN_VECTOR_SIMILARITY",
                "RAG_RETRIEVAL_MODE", "RAG_CROSS_ENCODER_ENABLED")) {
            assertEquals("", compose.getProperty("services.agent-service.environment." + variable), variable);
        }
    }

    private Properties load(Resource resource) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(resource);
        return yaml.getObject();
    }
}
