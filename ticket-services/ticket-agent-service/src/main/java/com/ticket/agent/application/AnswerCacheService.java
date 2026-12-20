package com.ticket.agent.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.cache.AgentKvStore;
import com.ticket.agent.application.cache.AgentKvStoreException;
import com.ticket.agent.application.pii.PiiMaskingContext;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 公共规则 RAG 答案缓存：key 含知识库版本、模型与 prompt 版本；归一化问题后精确匹配。
 * 只接受 RULE 公共规则答案，不缓存工具/订单/个性化回答。
 */
@Service
public class AnswerCacheService {

    private static final Logger log = LoggerFactory.getLogger(AnswerCacheService.class);

    private static final String KEY_PREFIX = "ticket:agent:answer-cache:";

    private final AgentKvStore kvStore;

    private final AgentAiProperties properties;

    private final ObjectMapper objectMapper;

    public AnswerCacheService(AgentKvStore kvStore, AgentAiProperties properties, ObjectMapper objectMapper) {
        this.kvStore = kvStore;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public Optional<CachedAnswer> get(String question, String modelId, String knowledgeVersion) {
        if (!properties.getCache().isEnabled() || PiiMaskingContext.containsSensitive(question)) {
            return Optional.empty();
        }
        try {
            return kvStore.get(key(question, modelId, knowledgeVersion)).
                    map(this::deserialize);
        } catch (RuntimeException e) {
            log.warn("读取规则答案缓存失败，按未命中处理", e);
            return Optional.empty();
        }
    }

    public void put(String question, String modelId, String knowledgeVersion, String answer, List<String> sources) {
        if (!properties.getCache().isEnabled() || answer == null || answer.isBlank()
                || PiiMaskingContext.containsSensitive(question)
                || PiiMaskingContext.containsSensitive(answer)) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(new CachedAnswer(answer,
                    sources == null ? List.of() : List.copyOf(sources)));
            kvStore.set(key(question, modelId, knowledgeVersion), json,
                    Duration.ofMinutes(Math.max(1L, properties.getCache().getTtlMinutes())));
        } catch (AgentKvStoreException | com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("写入规则答案缓存失败", e);
        }
    }

    String key(String question, String modelId, String knowledgeVersion) {
        String raw = String.valueOf(knowledgeVersion) + "|" + String.valueOf(modelId) + "|"
                + properties.getCache().getPromptVersion() + "|" + normalize(question);
        return KEY_PREFIX + sha256(raw);
    }

    String normalize(String question) {
        if (question == null) {
            return "";
        }
        return question.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{Punct}，。！？、；：（）【】《》“”‘’]+", "");
    }

    private String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").
                    digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private CachedAnswer deserialize(String json) {
        try {
            CachedAnswer answer = objectMapper.readValue(json, CachedAnswer.class);
            return new CachedAnswer(answer.answer(), answer.sources() == null ? List.of() : answer.sources());
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("规则答案缓存格式损坏，按未命中处理", e);
            throw new IllegalStateException("缓存格式损坏", e);
        }
    }

    public record CachedAnswer(String answer, List<String> sources) {

        public CachedAnswer {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }
}
