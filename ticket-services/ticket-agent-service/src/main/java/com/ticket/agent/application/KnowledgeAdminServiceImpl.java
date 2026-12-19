package com.ticket.agent.application;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.model.KnowledgeDocument;
import com.ticket.agent.domain.model.KnowledgeVersion;
import com.ticket.agent.domain.model.KnowledgeVersionStatus;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.domain.repository.KnowledgeRepository;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeIndexPublisher;
import com.ticket.agent.infrastructure.rag.KnowledgeVersionManager;
import com.ticket.agent.interfaces.dto.KnowledgeDraftRequest;
import com.ticket.agent.interfaces.dto.KnowledgeIndexResponse;
import com.ticket.agent.interfaces.dto.KnowledgeStatusResponse;
import com.ticket.agent.interfaces.dto.KnowledgeVersionResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * 知识库版本管理用例实现：草稿内容不可变，发布时计算向量并先写 ES/Redis 索引，再在事务里切换 active；
 * 回滚优先复用 MySQL 已持久化的向量（必要时复用已存在的 ES 索引），重建索引按需重新向量化。
 */
@Service
public class KnowledgeAdminServiceImpl implements KnowledgeAdminService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeAdminServiceImpl.class);

    private final KnowledgeRepository knowledgeRepository;

    private final KnowledgeBase knowledgeBase;

    private final KnowledgeVersionManager versionManager;

    private final KnowledgeIndexPublisher indexPublisher;

    private final KnowledgeActivationService activationService;

    private final EmbeddingModel embeddingModel;

    private final AgentAiProperties properties;

    public KnowledgeAdminServiceImpl(KnowledgeRepository knowledgeRepository, KnowledgeBase knowledgeBase,
                                     KnowledgeVersionManager versionManager, KnowledgeIndexPublisher indexPublisher,
                                     KnowledgeActivationService activationService,
                                     @Qualifier("knowledgeEmbeddingModel") EmbeddingModel embeddingModel,
                                     AgentAiProperties properties) {
        this.knowledgeRepository = knowledgeRepository;
        this.knowledgeBase = knowledgeBase;
        this.versionManager = versionManager;
        this.indexPublisher = indexPublisher;
        this.activationService = activationService;
        this.embeddingModel = embeddingModel;
        this.properties = properties;
    }

    @Override
    public List<KnowledgeVersionResponse> listVersions() {
        UserContext.requireAdmin();
        return knowledgeRepository.listVersions().stream().map(this::toResponse).toList();
    }

    @Override
    public KnowledgeStatusResponse status() {
        UserContext.requireAdmin();
        List<KnowledgeVersion> versions = knowledgeRepository.listVersions();
        KnowledgeVersionResponse active = knowledgeRepository.findActiveVersion().map(this::toResponse).orElse(null);
        return new KnowledgeStatusResponse(active, versions.size(),
                properties.getKnowledge().getElasticsearchUris().stream().anyMatch(StringUtils::hasText),
                properties.getKnowledge().getIndexPrefix());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public KnowledgeVersionResponse createDraft(KnowledgeDraftRequest request) {
        UserContext.requireAdmin();
        KnowledgeDraftRequest safeRequest = request == null ? new KnowledgeDraftRequest(null, null) : request;
        Long versionId = SnowflakeIdGenerator.getInstance().nextId();
        List<KnowledgeDocument> documents = new ArrayList<>();
        List<StoredKnowledgeChunk> chunks = new ArrayList<>();
        int chunkIndex = 0;
        boolean fromClasspath = safeRequest.documents() == null || safeRequest.documents().isEmpty();
        if (fromClasspath) {
            for (KnowledgeBase.ClasspathDocument source : knowledgeBase.classpathDocuments()) {
                Long documentId = SnowflakeIdGenerator.getInstance().nextId();
                documents.add(new KnowledgeDocument(documentId, versionId, source.source(),
                        documentTitle(source.source(), source.content()), source.content()));
                for (KnowledgeChunk chunk : knowledgeBase.parseMarkdown(source.source(), source.content())) {
                    chunks.add(toStoredChunk(versionId, documentId, chunkIndex++, chunk));
                }
            }
        } else {
            Set<String> keys = new HashSet<>();
            for (KnowledgeDraftRequest.DocumentUpload upload : safeRequest.documents()) {
                String docKey = upload.docKey().trim();
                if (!keys.add(docKey)) {
                    throw new BusinessException(ResultCode.PARAM_INVALID, "文档标识重复：" + docKey);
                }
                Long documentId = SnowflakeIdGenerator.getInstance().nextId();
                String title = StringUtils.hasText(upload.title()) ? upload.title().trim()
                        : documentTitle(docKey, upload.content());
                documents.add(new KnowledgeDocument(documentId, versionId, docKey, title, upload.content()));
                for (KnowledgeChunk chunk : knowledgeBase.parseMarkdown(docKey, upload.content())) {
                    chunks.add(toStoredChunk(versionId, documentId, chunkIndex++, chunk));
                }
            }
        }
        if (chunks.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文档未解析出有效片段，请检查标题与正文内容");
        }
        int versionNo = knowledgeRepository.nextVersionNo();
        String description = StringUtils.hasText(safeRequest.description()) ? safeRequest.description().trim()
                : (fromClasspath ? "从 classpath 导入默认知识库" : "上传文档 " + documents.size() + " 篇");
        KnowledgeVersion draft = new KnowledgeVersion(versionId, versionNo, KnowledgeVersionStatus.DRAFT,
                description, chunks.size(), "", "", 0, UserContext.getUserId(), null, null);
        knowledgeRepository.insertVersion(draft);
        knowledgeRepository.insertDocuments(documents);
        knowledgeRepository.insertChunks(chunks);
        return knowledgeRepository.findVersion(versionId).map(this::toResponse)
                .orElseGet(() -> toResponse(draft));
    }

    @Override
    public KnowledgeIndexResponse publish(Long versionId) {
        UserContext.requireAdmin();
        KnowledgeVersion version = requireVersion(versionId);
        if (version.status() != KnowledgeVersionStatus.DRAFT) {
            throw new BusinessException(ResultCode.CONFLICT, "只有草稿版本可以发布");
        }
        List<StoredKnowledgeChunk> chunks = requireChunks(versionId);
        Embedded embedded = embedAll(version, chunks);
        KnowledgeIndexPublisher.IndexOutcome outcome =
                indexPublisher.publish(embedded.version(), embedded.chunks(), false);
        activationService.activate(embedded.version(), embedded.chunks());
        versionManager.forceRefresh();
        return toIndexResponse(requireVersion(versionId), outcome);
    }

    @Override
    public KnowledgeIndexResponse rollback(Long versionId) {
        UserContext.requireAdmin();
        KnowledgeVersion version = requireVersion(versionId);
        if (version.status() == KnowledgeVersionStatus.DRAFT) {
            throw new BusinessException(ResultCode.CONFLICT, "草稿版本尚未发布，请先发布");
        }
        if (version.status() == KnowledgeVersionStatus.ACTIVE) {
            return new KnowledgeIndexResponse(toResponse(version), false, true, true, List.of());
        }
        List<StoredKnowledgeChunk> chunks = requireChunks(versionId);
        Embedded embedded = reuseOrEmbed(version, chunks);
        KnowledgeIndexPublisher.IndexOutcome outcome =
                indexPublisher.publish(embedded.version(), embedded.chunks(), true);
        activationService.activate(embedded.version(),
                embedded.persisted() ? List.of() : embedded.chunks());
        versionManager.forceRefresh();
        return toIndexResponse(requireVersion(versionId), outcome);
    }

    @Override
    public KnowledgeIndexResponse reindex(Long versionId, boolean reembed) {
        UserContext.requireAdmin();
        KnowledgeVersion version = requireVersion(versionId);
        if (version.status() == KnowledgeVersionStatus.DRAFT) {
            throw new BusinessException(ResultCode.CONFLICT, "草稿版本尚未发布，请先发布后再重建索引");
        }
        List<StoredKnowledgeChunk> chunks = requireChunks(versionId);
        Embedded embedded = reembed ? embedAll(version, chunks) : reuseOrEmbed(version, chunks);
        if (!embedded.persisted()) {
            activationService.updateIndexData(embedded.version(), embedded.chunks());
        }
        KnowledgeIndexPublisher.IndexOutcome outcome =
                indexPublisher.publish(embedded.version(), embedded.chunks(), false);
        if (embedded.version().status() == KnowledgeVersionStatus.ACTIVE) {
            versionManager.forceRefresh();
        }
        log.info("知识库索引重建完成 versionId={} reembed={} esIndexed={} esReused={} redisSnapshot={}",
                versionId, reembed, outcome.esIndexed(), outcome.esReused(), outcome.redisSnapshot());
        return toIndexResponse(requireVersion(versionId), outcome);
    }

    private KnowledgeVersion requireVersion(Long versionId) {
        return knowledgeRepository.findVersion(versionId).orElseThrow(() ->
                new BusinessException(ResultCode.NOT_FOUND, "知识库版本不存在：" + versionId));
    }

    private List<StoredKnowledgeChunk> requireChunks(Long versionId) {
        List<StoredKnowledgeChunk> chunks = knowledgeRepository.findChunks(versionId);
        if (chunks.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "该知识库版本没有片段");
        }
        return chunks;
    }

    private Embedded reuseOrEmbed(KnowledgeVersion version, List<StoredKnowledgeChunk> chunks) {
        boolean reusable = version.embeddingDimensions() > 0 && chunks.stream().
                allMatch(chunk -> chunk.embedding().size() == version.embeddingDimensions());
        if (reusable) {
            return new Embedded(version, chunks, true);
        }
        return embedAll(version, chunks);
    }

    private Embedded embedAll(KnowledgeVersion version, List<StoredKnowledgeChunk> chunks) {
        try {
            List<String> texts = chunks.stream().map(StoredKnowledgeChunk::content).toList();
            List<float[]> vectors = embeddingModel.embed(texts);
            if (vectors.size() != chunks.size()) {
                throw new IllegalStateException("embedding 返回数量与片段数量不一致");
            }
            int dimensions = vectors.isEmpty() ? 0 : vectors.get(0).length;
            if (dimensions <= 0) {
                throw new IllegalStateException("embedding 返回空向量");
            }
            List<StoredKnowledgeChunk> embeddedChunks = new ArrayList<>(chunks.size());
            for (int i = 0; i < chunks.size(); i++) {
                float[] vector = vectors.get(i);
                if (vector == null || vector.length != dimensions) {
                    throw new IllegalStateException("embedding 维度不一致 chunkIndex=" + i);
                }
                embeddedChunks.add(chunks.get(i).withEmbedding(floats(vector)));
            }
            String provider = properties.getEmbedding().getProvider();
            boolean local = !StringUtils.hasText(provider) || "local".equalsIgnoreCase(provider);
            String normalizedProvider = local ? "local" : provider.trim().toLowerCase();
            String model = local ? "local-hash" : properties.getEmbedding().getModel();
            KnowledgeVersion updated = new KnowledgeVersion(version.id(), version.versionNo(), version.status(),
                    version.description(), chunks.size(), normalizedProvider, model, dimensions,
                    version.createdBy(), version.publishedAt(), version.createTime());
            return new Embedded(updated, embeddedChunks, false);
        } catch (RuntimeException e) {
            log.warn("知识片段向量化失败 versionId={}", version.id(), e);
            throw new BusinessException(ResultCode.AI_SERVICE_UNAVAILABLE,
                    "知识片段向量化失败，请检查 embedding 服务配置与状态后重试");
        }
    }

    private List<Float> floats(float[] vector) {
        List<Float> values = new ArrayList<>(vector.length);
        for (float value : vector) {
            values.add(value);
        }
        return values;
    }

    private StoredKnowledgeChunk toStoredChunk(Long versionId, Long documentId, int chunkIndex,
                                               KnowledgeChunk chunk) {
        return new StoredKnowledgeChunk(SnowflakeIdGenerator.getInstance().nextId(), versionId, documentId,
                chunkIndex, chunk.title(), chunk.content(), chunk.keywords(), chunk.source(),
                sha256(chunk.title() + "\n" + chunk.content()), List.of());
    }

    private String documentTitle(String docKey, String content) {
        for (String line : content.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#")) {
                String title = trimmed.replaceFirst("^#+\\s*", "").trim();
                if (!title.isEmpty()) {
                    return title.length() > 200 ? title.substring(0, 200) : title;
                }
            }
        }
        return docKey;
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }

    private KnowledgeVersionResponse toResponse(KnowledgeVersion version) {
        return new KnowledgeVersionResponse(version.id(), version.versionNo(), version.status().name(),
                version.status() == KnowledgeVersionStatus.ACTIVE, version.description(), version.chunkCount(),
                version.embeddingProvider(), version.embeddingModel(), version.embeddingDimensions(),
                version.createdBy(), version.publishedAt(), version.createTime());
    }

    private KnowledgeIndexResponse toIndexResponse(KnowledgeVersion version,
                                                   KnowledgeIndexPublisher.IndexOutcome outcome) {
        return new KnowledgeIndexResponse(toResponse(version), outcome.esIndexed(), outcome.esReused(),
                outcome.redisSnapshot(), outcome.warnings());
    }

    private record Embedded(KnowledgeVersion version, List<StoredKnowledgeChunk> chunks, boolean persisted) {
    }
}
