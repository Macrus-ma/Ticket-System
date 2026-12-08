package com.ticket.program.domain.repository;

import com.ticket.program.domain.search.ProgramSearchDocument;
import com.ticket.program.domain.search.ProgramSearchPage;
import com.ticket.program.domain.search.ProgramSearchQuery;

import java.util.List;

/**
 * 节目搜索端口（Elasticsearch）。实现失败时由应用服务降级到 MySQL 查询。
 */
public interface ProgramSearchRepository {

    boolean isAvailable();

    void ensureIndex();

    long count();

    void reindexAll(List<ProgramSearchDocument> documents);

    void index(ProgramSearchDocument document);

    ProgramSearchPage search(ProgramSearchQuery query);
}
