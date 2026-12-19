package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 规则知识库：启动时把 resources/knowledge/*.md 按标题/水平线切块放入内存，
 * 检索用「关键词表 + 中文 2-gram」的词项配合简化 BM25 打分，完全不依赖向量模型，
 * 因此未配置 AI Key 时规则助手仍能返回命中的规则原文。
 * <p>
 * 版本化后本类仍是关键词检索与离线降级的唯一入口：知识库管理员发布/回滚 active 版本时，
 * 由 {@link KnowledgeVersionManager} 调用 {@link #replaceChunks(List)} 原子替换内存片段，
 * 未发布任何版本时保持 classpath 默认知识库。
 * </p>
 */
@Component
public class KnowledgeBase {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBase.class);

    private static final Pattern HEADING_PATTERN = Pattern.compile("^#{1,6}\\s*(.+)$");

    private static final Pattern CJK_PATTERN = Pattern.compile("[\\u4e00-\\u9fa5]");

    /**
     * 票务规则常见词。查询命中这些词时做同义扩展，避免只靠 2-gram 召回噪声。
     */
    private static final Map<String, String> SYNONYMS = Map.ofEntries(
            Map.entry("退钱", "退票"),
            Map.entry("退款", "退票"),
            Map.entry("退单", "退票"),
            Map.entry("取消订单", "退票"),
            Map.entry("买票", "订票"),
            Map.entry("购票", "订票"),
            Map.entry("下单", "订票"),
            Map.entry("预定", "订票"),
            Map.entry("预订", "订票"),
            Map.entry("改期", "改签"),
            Map.entry("换票", "改签"),
            Map.entry("开发票", "发票"),
            Map.entry("小孩", "儿童"),
            Map.entry("孩子", "儿童"),
            Map.entry("身份证", "实名"));

    private static final List<String> VOCABULARY = List.of(
            "退票", "退款", "取消订单", "退钱", "订票", "购票", "买票", "下单", "改签", "换票",
            "发票", "儿童", "学生", "入场", "实名", "证件", "支付", "订单", "余票", "限购",
            "开演", "选座", "座位", "手续费", "退还", "到账", "超时", "关单", "优惠", "折扣",
            "退单", "退款单", "演出", "票档", "纸质票", "电子票", "转赠"
    );

    /** volatile + 整体替换，让检索线程看到完整快照，避免版本切换时读到半更新列表 */
    private volatile List<Document> documents = List.of();

    @PostConstruct
    public void load() {
        replaceChunks(loadClasspathChunks());
    }

    /** 从 classpath 读取全部默认知识，供启动加载与管理员创建初版草稿复用 */
    public List<KnowledgeChunk> loadClasspathChunks() {
        List<KnowledgeChunk> chunks = new ArrayList<>();
        for (ClasspathDocument document : classpathDocuments()) {
            chunks.addAll(parseMarkdown(document.source(), document.content()));
        }
        return List.copyOf(chunks);
    }

    /** 读取 classpath 原始 Markdown 文档（保留文件名作为 source），供创建版本草稿落库 */
    public List<ClasspathDocument> classpathDocuments() {
        ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        List<ClasspathDocument> result = new ArrayList<>();
        try {
            Resource[] resources = resolver.getResources("classpath*:knowledge/*.md");
            Arrays.sort(resources, Comparator.comparing(resource -> {
                String filename = resource.getFilename();
                return filename == null ? "" : filename;
            }));
            for (Resource resource : resources) {
                String source = resource.getFilename() == null ? "knowledge" : resource.getFilename();
                result.add(new ClasspathDocument(source, resource.getContentAsString(StandardCharsets.UTF_8)));
            }
        } catch (IOException e) {
            log.warn("规则知识库加载失败，规则助手将只能返回兜底提示", e);
        }
        return List.copyOf(result);
    }

    /**
     * 把一篇 Markdown 按水平线与标题切分为片段。上传文档创建草稿时复用同一套切分口径，
     * 保证 classpath 初版与后台上传的知识片段结构一致。
     */
    public List<KnowledgeChunk> parseMarkdown(String source, String text) {
        List<KnowledgeChunk> chunks = new ArrayList<>();
        if (text == null) {
            return chunks;
        }
        String[] sections = text.replace("\r\n", "\n").split("(?m)^\\s*---\\s*$");
        for (String section : sections) {
            String normalized = section.trim();
            if (normalized.length() < 20) {
                continue;
            }
            for (String piece : splitByHeading(normalized)) {
                String content = piece.trim();
                if (content.length() < 20) {
                    continue;
                }
                String title = extractTitle(content);
                String keywords = buildKeywords(title + "\n" + content);
                chunks.add(new KnowledgeChunk(title, content, keywords, source));
            }
        }
        return chunks;
    }

    /**
     * 用新的知识片段整体替换当前关键词索引。版本切换/回滚时调用，不重启服务即可生效。
     */
    public synchronized void replaceChunks(List<KnowledgeChunk> chunks) {
        List<Document> next = new ArrayList<>();
        if (chunks != null) {
            for (KnowledgeChunk chunk : chunks) {
                if (chunk == null || chunk.content() == null || chunk.content().isBlank()) {
                    continue;
                }
                String title = chunk.title() == null || chunk.title().isBlank() ? "规则片段" : chunk.title();
                String keywords = chunk.keywords() == null || chunk.keywords().isBlank()
                        ? buildKeywords(title + "\n" + chunk.content()) : chunk.keywords();
                String source = chunk.source() == null || chunk.source().isBlank() ? "knowledge" : chunk.source();
                next.add(new Document(title, chunk.content(), keywords, source,
                        tokenize(chunk.content()), chunk.content().length()));
            }
        }
        documents = List.copyOf(next);
        log.info("规则知识库加载完成，共 {} 个片段", next.size());
    }

    /**
     * 按查询检索 TopK 规则片段；没有命中时返回空列表，由调用方给兜底提示。
     */
    public List<KnowledgeChunk> retrieve(String query, int topK) {
        List<Document> current = documents;
        if (query == null || query.isBlank() || current.isEmpty()) {
            return List.of();
        }
        List<String> terms = expandTerms(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        int documentCount = current.size();
        double averageLength = current.stream().mapToInt(document -> document.length).average().orElse(1D);
        Map<String, Integer> documentFrequency = buildDocumentFrequency(current, terms);
        List<ScoredDocument> scored = new ArrayList<>();
        for (Document document : current) {
            double score = 0D;
            for (String term : terms) {
                int frequency = document.frequency.getOrDefault(term, 0);
                if (frequency == 0) {
                    continue;
                }
                int df = documentFrequency.getOrDefault(term, 0);
                double idf = Math.log(1D + (documentCount - df + 0.5D) / (df + 0.5D));
                double normalizer = frequency + 1.2D * (1D - 0.75D + 0.75D * document.length / averageLength);
                score += idf * frequency * 2.2D / normalizer;
                if (document.title.contains(term)) {
                    // 标题命中通常比正文命中更相关，给固定加权
                    score += idf * 0.6D;
                }
            }
            if (score > 0D) {
                scored.add(new ScoredDocument(document, score));
            }
        }
        return scored.stream().
                sorted(Comparator.comparingDouble(ScoredDocument::score).reversed()).
                limit(Math.max(1, topK)).
                map(item -> new KnowledgeChunk(item.document.title, item.document.content,
                        item.document.keywords, item.document.source)).
                toList();
    }

    /**
     * 全量规则片段，供向量索引在启动时灌库使用。
     */
    public List<KnowledgeChunk> allChunks() {
        return documents.stream().
                map(document -> new KnowledgeChunk(document.title, document.content,
                        document.keywords, document.source)).
                toList();
    }

    /**
     * 拼成模型可用的规则上下文。
     */
    public String formatContext(List<KnowledgeChunk> chunks) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            KnowledgeChunk chunk = chunks.get(i);
            builder.append("【片段").append(i + 1).append("：").append(chunk.title()).append("】\n").
                    append(chunk.content()).append("\n\n");
        }
        return builder.toString().trim();
    }

    /**
     * 无模型时直接返回规则原文，保证离线可用。
     */
    public String formatOfflineAnswer(String query, List<KnowledgeChunk> chunks) {
        if (chunks.isEmpty()) {
            return "规则库中未找到与「" + query + "」匹配的规则，请补充关键词（例如：退票、订票、儿童票、发票）。";
        }
        StringBuilder builder = new StringBuilder("（当前未配置 AI 模型，以下为规则库命中的原文）\n\n");
        for (KnowledgeChunk chunk : chunks) {
            builder.append("### ").append(chunk.title()).append("\n").
                    append(chunk.content()).append("\n\n");
        }
        return builder.toString().trim();
    }

    /**
     * 一个水平线片段内如果出现多个标题，说明作者按章节连续书写，需要再按标题拆成独立规则块。
     */
    private List<String> splitByHeading(String section) {
        String[] lines = section.split("\n");
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : lines) {
            boolean heading = HEADING_PATTERN.matcher(line.trim()).matches();
            if (heading && current.length() > 0) {
                chunks.add(current.toString());
                current.setLength(0);
            }
            current.append(line).append('\n');
        }
        if (current.length() > 0) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    private String extractTitle(String content) {
        for (String line : content.split("\n")) {
            Matcher matcher = HEADING_PATTERN.matcher(line.trim());
            if (matcher.matches()) {
                return matcher.group(1).trim();
            }
        }
        String firstLine = content.split("\n")[0].trim();
        return firstLine.length() > 30 ? firstLine.substring(0, 30) : firstLine;
    }

    private String buildKeywords(String text) {
        List<String> hits = new ArrayList<>();
        for (String word : VOCABULARY) {
            if (text.contains(word)) {
                hits.add(word);
            }
        }
        return String.join(",", hits);
    }

    /**
     * 查询词项：同义扩展后的规则词 + 中文 2-gram + 英文/数字单词。
     */
    private List<String> expandTerms(String query) {
        String normalized = query.toLowerCase(Locale.ROOT);
        List<String> terms = new ArrayList<>();
        for (Map.Entry<String, String> entry : SYNONYMS.entrySet()) {
            if (normalized.contains(entry.getKey())) {
                terms.add(entry.getValue());
            }
        }
        for (String word : VOCABULARY) {
            if (normalized.contains(word)) {
                terms.add(word);
            }
        }
        for (String word : normalized.split("[^\\u4e00-\\u9fa5a-z0-9]+")) {
            if (word.length() >= 2 && !CJK_PATTERN.matcher(word).find()) {
                terms.add(word);
            }
        }
        for (int i = 0; i + 1 < normalized.length(); i++) {
            String bigram = normalized.substring(i, i + 2);
            if (CJK_PATTERN.matcher(bigram).matches()) {
                terms.add(bigram);
            }
        }
        return terms.stream().filter(term -> term.length() >= 2).distinct().toList();
    }

    private Map<String, Integer> buildDocumentFrequency(List<Document> current, List<String> terms) {
        Map<String, Integer> documentFrequency = new HashMap<>();
        for (String term : terms) {
            int count = 0;
            for (Document document : current) {
                if (document.frequency.containsKey(term)) {
                    count++;
                }
            }
            documentFrequency.put(term, count);
        }
        return documentFrequency;
    }

    private Map<String, Integer> tokenize(String text) {
        Map<String, Integer> frequency = new HashMap<>();
        String normalized = text.toLowerCase(Locale.ROOT);
        for (String term : expandTerms(normalized)) {
            frequency.merge(term, 1, Integer::sum);
        }
        return frequency;
    }

    /** classpath 原始文档，供后台创建知识库初版草稿 */
    public record ClasspathDocument(String source, String content) {
    }

    private record Document(String title, String content, String keywords, String source,
                            Map<String, Integer> frequency, int length) {
    }

    private record ScoredDocument(Document document, double score) {
    }
}
