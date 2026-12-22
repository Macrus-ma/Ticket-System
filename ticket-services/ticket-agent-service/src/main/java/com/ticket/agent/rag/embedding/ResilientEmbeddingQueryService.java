package com.ticket.agent.rag.embedding;

import com.ticket.agent.ai.ModelCircuitBreaker;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.pii.PiiMaskingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Callable;

/**
 * 查询 embedding 的韧性包装：超时、按模型熔断与查询向量缓存。
 * <p>
 * 查询向量缓存只保存非 PII 问题；缓存 key 包含 provider、模型和维度，避免配置切换后误用旧向量。
 * 索引构建仍由 embedding 模型直接完成，超时或熔断后的向量检索返回空结果，由混合检索退化为关键词。
 * </p>
 */
@Service
public class ResilientEmbeddingQueryService {

    private static final Logger log = LoggerFactory.getLogger(ResilientEmbeddingQueryService.class);

    private final EmbeddingModel embeddingModel;

    private final AgentAiProperties properties;

    private final ExecutorService executorService;

    private final ModelCircuitBreaker circuitBreaker;

    private final ConcurrentHashMap<String, CachedVector> queryCache;

    private final long queryCacheMaxSize;

    public ResilientEmbeddingQueryService(
            @Qualifier("knowledgeEmbeddingModel") EmbeddingModel embeddingModel,
            AgentAiProperties properties,
            @Qualifier("embeddingQueryExecutor") ExecutorService executorService) {
        this.embeddingModel = embeddingModel;
        this.properties = properties;
        this.executorService = executorService;
        AgentAiProperties.EmbeddingSpec spec = properties.getEmbedding();
        AgentAiProperties.EmbeddingSpec.EmbeddingCircuitBreakerSpec breakerSpec = spec.getCircuitBreaker();
        this.circuitBreaker = new ModelCircuitBreaker(
                breakerSpec == null ? 3 : breakerSpec.getFailureThreshold(),
                breakerSpec == null ? 30_000L : breakerSpec.getCooldownMs(),
                System::currentTimeMillis);
        this.queryCacheMaxSize = Math.max(1L, spec.getQueryCacheMaxSize());
        this.queryCache = spec.isQueryCacheEnabled() ? new ConcurrentHashMap<>() : null;
    }

    /**
     * 查询向量化；失败返回空列表，由调用方退化为关键词检索，不向聊天主流程抛出异常。
     */
    public List<Float> embedQuery(String query) {
        if (query == null || query.isBlank() || embeddingModel == null) {
            return List.of();
        }
        String text = query.trim();
        boolean cacheable = queryCache != null && !PiiMaskingContext.containsSensitive(text);
        String cacheKey = cacheable ? cacheKey(text) : "";
        if (cacheable) {
            CachedVector cached = queryCache.get(cacheKey);
            if (cached != null && cached.expiresAt() > System.currentTimeMillis()) {
                return cached.value();
            }
            if (cached != null) {
                queryCache.remove(cacheKey, cached);
            }
        }
        float[] vector = execute(() -> embeddingModel.embed(text));
        if (vector == null || vector.length == 0) {
            circuitBreaker.recordFailure();
            return List.of();
        }
        List<Float> result = List.copyOf(toFloats(vector));
        if (cacheable) {
            cacheVector(cacheKey, result);
        }
        return result;
    }

    public void clearQueryCache() {
        if (queryCache != null) {
            queryCache.clear();
        }
    }

    /**
     * 索引构建等批量 embedding 调用使用同一超时/熔断保护，但不做查询缓存。
     */
    public List<float[]> embedTexts(List<String> texts) {
        if (texts == null || texts.isEmpty() || embeddingModel == null) {
            return List.of();
        }
        List<float[]> vectors = execute(() -> embeddingModel.embed(texts));
        return vectors == null ? List.of() : vectors;
    }

    private <T> T execute(Callable<T> action) {
        if (!circuitBreaker.allowRequest()) {
            log.debug("embedding 熔断打开，跳过调用");
            return null;
        }
        Future<T> future = null;
        try {
            future = executorService.submit(action);
            T result = future.get(Math.max(1L, properties.getEmbedding().getTimeoutMs()),
                    TimeUnit.MILLISECONDS);
            if (result == null) {
                circuitBreaker.recordFailure();
                return null;
            }
            circuitBreaker.recordSuccess();
            return result;
        } catch (TimeoutException e) {
            if (future != null) {
                future.cancel(true);
            }
            circuitBreaker.recordFailure();
            log.warn("embedding 调用超时 timeoutMs={}", properties.getEmbedding().getTimeoutMs());
            return null;
        } catch (InterruptedException e) {
            if (future != null) {
                future.cancel(true);
            }
            circuitBreaker.recordFailure();
            Thread.currentThread().interrupt();
            log.warn("embedding 调用被中断");
            return null;
        } catch (ExecutionException | RuntimeException e) {
            if (future != null) {
                future.cancel(true);
            }
            circuitBreaker.recordFailure();
            log.warn("embedding 调用失败: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private void cacheVector(String key, List<Float> vector) {
        if (queryCache.size() >= queryCacheMaxSize) {
            var iterator = queryCache.keySet().iterator();
            if (iterator.hasNext()) {
                iterator.next();
                iterator.remove();
            }
        }
        long expiresAt = System.currentTimeMillis()
                + Math.max(1L, properties.getEmbedding().getQueryCacheTtlMinutes()) * 60_000L;
        queryCache.put(key, new CachedVector(vector, expiresAt));
    }

    private String cacheKey(String query) {
        AgentAiProperties.EmbeddingSpec spec = properties.getEmbedding();
        return String.valueOf(spec.getProvider()) + "|" + String.valueOf(spec.getModel()) + "|"
                + spec.getDimensions() + "|" + String.valueOf(spec.getBaseUrl()) + "|" + query;
    }

    private List<Float> toFloats(float[] vector) {
        List<Float> values = new ArrayList<>(vector.length);
        for (float value : vector) {
            values.add(value);
        }
        return values;
    }

    private record CachedVector(List<Float> value, long expiresAt) {
    }
}
