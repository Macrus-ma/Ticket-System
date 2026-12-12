package com.ticket.program.infrastructure.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.ticket.program.domain.repository.ProgramSearchRepository;
import com.ticket.program.domain.search.ProgramSearchDocument;
import com.ticket.program.domain.search.ProgramSearchPage;
import com.ticket.program.domain.search.ProgramSearchQuery;
import com.ticket.program.infrastructure.config.ProgramSearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Elasticsearch 搜索实现（官方 Java Client 9.x，版本由 Spring Boot BOM 管理）。
 * 索引使用 cjk 分词器，中文按二元组切分，无需安装 IK 插件即可获得可用的中文检索效果。
 */
@Component
public class ElasticsearchProgramSearchRepository implements ProgramSearchRepository {

    private static final Logger log = LoggerFactory.getLogger(ElasticsearchProgramSearchRepository.class);

    private static final String INDEX_MAPPING = """
            {
              "settings": {
                "number_of_shards": 1,
                "number_of_replicas": 0
              },
              "mappings": {
                "properties": {
                  "id":           { "type": "long" },
                  "title":        { "type": "text", "analyzer": "cjk",
                                    "fields": { "kw": { "type": "keyword", "ignore_above": 256 } } },
                  "subtitle":     { "type": "text", "analyzer": "cjk" },
                  "categoryId":   { "type": "long" },
                  "categoryName": { "type": "keyword" },
                  "areaId":       { "type": "long" },
                  "cityName":     { "type": "text", "analyzer": "cjk",
                                    "fields": { "kw": { "type": "keyword" } } },
                  "venueName":    { "type": "text", "analyzer": "cjk" },
                  "showTime":     { "type": "date" },
                  "showTimeEpoch":{ "type": "long" },
                  "posterUrl":    { "type": "keyword", "index": false },
                  "description":  { "type": "text", "analyzer": "cjk" },
                  "minPrice":     { "type": "double" },
                  "maxPrice":     { "type": "double" },
                  "status":       { "type": "integer" }
                }
              }
            }
            """;

    private final ObjectProvider<ElasticsearchClient> clientProvider;
    private final ProgramSearchProperties properties;

    public ElasticsearchProgramSearchRepository(ObjectProvider<ElasticsearchClient> clientProvider,
                                                ProgramSearchProperties properties) {
        this.clientProvider = clientProvider;
        this.properties = properties;
    }

    @Override
    public boolean isAvailable() {
        return properties.isEnabled() && clientProvider.getIfAvailable() != null;
    }

    @Override
    public void ensureIndex() {
        try {
            ElasticsearchClient client = requireClient();
            String indexName = properties.getIndexName();
            boolean exists = client.indices().exists(e -> e.index(indexName)).value();
            if (exists) {
                return;
            }
            client.indices().create(c -> c.index(indexName)
                    .withJson(new ByteArrayInputStream(INDEX_MAPPING.getBytes(StandardCharsets.UTF_8))));
            log.info("已创建 Elasticsearch 索引 {}", indexName);
        } catch (IOException e) {
            throw new IllegalStateException("Elasticsearch 索引初始化失败：" + e.getMessage(), e);
        }
    }

    @Override
    public long count() {
        try {
            return requireClient().count(c -> c.index(properties.getIndexName())).count();
        } catch (IOException e) {
            throw new IllegalStateException("Elasticsearch 统计文档数失败：" + e.getMessage(), e);
        }
    }

    @Override
    public void reindexAll(List<ProgramSearchDocument> documents) {
        if (documents.isEmpty()) {
            return;
        }
        try {
            ElasticsearchClient client = requireClient();
            String indexName = properties.getIndexName();
            List<BulkOperation> operations = documents.stream()
                    .map(document -> BulkOperation.of(op -> op.index(idx -> idx
                            .index(indexName)
                            .id(String.valueOf(document.id()))
                            .document(toMap(document)))))
                    .toList();
            BulkResponse response = client.bulk(BulkRequest.of(b -> b.operations(operations).refresh(Refresh.True)));
            if (response.errors()) {
                response.items().stream()
                        .filter(item -> item.error() != null)
                        .limit(5)
                        .forEach(item -> log.error("ES 索引文档失败 id={} error={}",
                                item.id(), item.error().reason()));
                throw new IllegalStateException("ES 批量索引存在失败文档");
            }
            log.info("Elasticsearch 全量重建完成，文档数={} 索引={}", documents.size(), indexName);
        } catch (IOException e) {
            throw new IllegalStateException("Elasticsearch 批量索引失败：" + e.getMessage(), e);
        }
    }

    @Override
    public void index(ProgramSearchDocument document) {
        try {
            requireClient().index(i -> i
                    .index(properties.getIndexName())
                    .id(String.valueOf(document.id()))
                    .document(toMap(document))
                    .refresh(Refresh.WaitFor));
        } catch (IOException e) {
            throw new IllegalStateException("Elasticsearch 单条索引失败：" + e.getMessage(), e);
        }
    }

    @Override
    public ProgramSearchPage search(ProgramSearchQuery query) {
        try {
            ElasticsearchClient client = requireClient();
            String indexName = properties.getIndexName();
            List<SortOptions> sorts = buildSorts(query.sort());
            SearchResponse<Map> response = client.search(s -> {
                s.index(indexName)
                        .from((int) query.offset())
                        .size(query.pageSize())
                        .query(q -> q.bool(b -> {
                            if (query.keyword() != null && !query.keyword().isBlank()) {
                                b.must(m -> m.multiMatch(mm -> mm
                                        .query(query.keyword().trim())
                                        .fields("title^4", "subtitle^2", "venueName^2", "cityName", "description")
                                        .operator(Operator.And)
                                        .type(TextQueryType.BestFields)));
                            }
                            if (query.categoryId() != null) {
                                b.filter(f -> f.term(t -> t.field("categoryId").value(query.categoryId())));
                            }
                            if (query.cityId() != null) {
                                b.filter(f -> f.term(t -> t.field("areaId").value(query.cityId())));
                            }
                            b.filter(f -> f.term(t -> t.field("status").value(1)));
                            if (query.onlyOnSaleAndUpcoming()) {
                                long now = System.currentTimeMillis();
                                b.filter(f -> f.range(r -> r.number(n -> n
                                        .field("showTimeEpoch")
                                        .gt((double) now))));
                            }
                            return b;
                        }))
                        .sort(sorts);
                return s;
            }, Map.class);

            List<ProgramSearchDocument> records = new ArrayList<>();
            for (Hit<Map> hit : response.hits().hits()) {
                Map<?, ?> source = hit.source();
                if (source != null) {
                    records.add(toDocument(source));
                }
            }
            long total = response.hits().total() == null ? records.size() : response.hits().total().value();
            return new ProgramSearchPage(records, total);
        } catch (IOException e) {
            throw new IllegalStateException("Elasticsearch 查询失败：" + e.getMessage(), e);
        }
    }

    private List<SortOptions> buildSorts(String sort) {
        List<SortOptions> sorts = new ArrayList<>(2);
        switch (sort == null ? "showTime" : sort) {
            case "priceAsc" -> sorts.add(SortOptions.of(s -> s.field(f -> f
                    .field("minPrice").order(SortOrder.Asc).missing("_last"))));
            case "priceDesc" -> sorts.add(SortOptions.of(s -> s.field(f -> f
                    .field("maxPrice").order(SortOrder.Desc).missing("_last"))));
            default -> sorts.add(SortOptions.of(s -> s.field(f -> f
                    .field("showTime").order(SortOrder.Asc))));
        }
        if (!"showTime".equals(sort)) {
            sorts.add(SortOptions.of(s -> s.field(f -> f.field("showTime").order(SortOrder.Asc))));
        }
        return sorts;
    }

    private Map<String, Object> toMap(ProgramSearchDocument document) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", document.id());
        map.put("title", document.title());
        map.put("subtitle", document.subtitle());
        map.put("categoryId", document.categoryId());
        map.put("categoryName", document.categoryName());
        map.put("areaId", document.areaId());
        map.put("cityName", document.cityName());
        map.put("venueName", document.venueName());
        map.put("showTime", document.showTime() == null ? null : document.showTime().toString());
        map.put("showTimeEpoch", document.showTime() == null ? null
                : document.showTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        map.put("posterUrl", document.posterUrl());
        map.put("description", document.description());
        map.put("minPrice", document.minPrice() == null ? null : document.minPrice().doubleValue());
        map.put("maxPrice", document.maxPrice() == null ? null : document.maxPrice().doubleValue());
        map.put("status", document.status());
        return map;
    }

    private ProgramSearchDocument toDocument(Map<?, ?> source) {
        return new ProgramSearchDocument(
                toLong(source.get("id")),
                toText(source.get("title")),
                toText(source.get("subtitle")),
                toLong(source.get("categoryId")),
                toText(source.get("categoryName")),
                toLong(source.get("areaId")),
                toText(source.get("cityName")),
                toText(source.get("venueName")),
                toDateTime(source.get("showTime")),
                toText(source.get("posterUrl")),
                toText(source.get("description")),
                toDecimal(source.get("minPrice")),
                toDecimal(source.get("maxPrice")),
                source.get("status") == null ? 1 : toInt(source.get("status")));
    }

    private ElasticsearchClient requireClient() {
        ElasticsearchClient client = clientProvider.getIfAvailable();
        if (client == null) {
            throw new IllegalStateException("ElasticsearchClient 未就绪");
        }
        return client;
    }

    private String toText(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return value == null ? null : Long.valueOf(String.valueOf(value));
    }

    private Integer toInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null ? null : Integer.valueOf(String.valueOf(value));
    }

    private BigDecimal toDecimal(Object value) {
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        return value == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(value));
    }

    /**
     * 解析 ES 返回的开演时间。showTime 是文档的可空字段（老数据/脏数据允许没有），
     * 返回 null 只表示「缺省值」而不是错误；解析失败时告警并降级为空，整条文档照常返回。
     */
    private LocalDateTime toDateTime(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return parseDateTime(text).orElseGet(() -> {
            log.warn("无法解析 ES 返回的 showTime={}", text);
            return null;
        });
    }

    /** 先按本地日期时间解析；ES 可能返回带时区的 ISO 时间，再按 OffsetDateTime 兜底一次 */
    private Optional<LocalDateTime> parseDateTime(String text) {
        try {
            return Optional.of(LocalDateTime.parse(text));
        } catch (DateTimeParseException e) {
            try {
                return Optional.of(java.time.OffsetDateTime.parse(text).toLocalDateTime());
            } catch (DateTimeParseException ignored) {
                return Optional.empty();
            }
        }
    }
}
