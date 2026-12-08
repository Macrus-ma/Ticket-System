package com.ticket.program.application;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.ProgramCategory;
import com.ticket.program.domain.repository.ProgramCategoryRepository;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.ProgramSearchRepository;
import com.ticket.program.domain.search.ProgramSearchDocument;
import com.ticket.program.domain.search.ProgramSearchPage;
import com.ticket.program.domain.search.ProgramSearchQuery;
import com.ticket.program.infrastructure.config.ProgramSearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 节目搜索用例：优先走 Elasticsearch，异常/未启用时返回 null 由调用方降级到 MySQL。
 * 写侧（新增/编辑/上下架）同步维护索引，启动时按配置全量重建，保证搜索与 DB 一致。
 */
@Service
public class ProgramSearchApplicationService {

    private static final Logger log = LoggerFactory.getLogger(ProgramSearchApplicationService.class);

    private final ProgramSearchRepository programSearchRepository;
    private final ProgramSearchProperties properties;
    private final ProgramRepository programRepository;
    private final ProgramCategoryRepository programCategoryRepository;

    public ProgramSearchApplicationService(ProgramSearchRepository programSearchRepository,
                                           ProgramSearchProperties properties,
                                           ProgramRepository programRepository,
                                           ProgramCategoryRepository programCategoryRepository) {
        this.programSearchRepository = programSearchRepository;
        this.properties = properties;
        this.programRepository = programRepository;
        this.programCategoryRepository = programCategoryRepository;
    }

    /**
     * 列表搜索。返回 null 表示 ES 不可用，调用方应降级到数据库查询。
     */
    public PageResult<ProgramDTO> search(Long cityId, Long categoryId, String keyword,
                                         Integer page, Integer size, String sort) {
        if (!properties.isEnabled() || !programSearchRepository.isAvailable()) {
            return null;
        }
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null || size < 1 ? 10 : Math.min(size, 100);
        try {
            ProgramSearchPage result = programSearchRepository.search(new ProgramSearchQuery(
                    cityId, categoryId, keyword, pageNo, pageSize, sort, false));
            List<ProgramDTO> records = result.records().stream().map(this::toDTO).toList();
            return PageResult.of(records, result.total(), pageNo, pageSize);
        } catch (RuntimeException e) {
            log.warn("Elasticsearch 查询失败，降级 MySQL：{}", e.getMessage());
            return null;
        }
    }

    /**
     * AI 工具搜索：只返回在售且未开演的节目；失败返回 null 交给 MySQL 兜底。
     */
    public List<ProgramDTO> searchOnSaleAndUpcoming(Long cityId, String keyword, Integer page, Integer size) {
        if (!properties.isEnabled() || !programSearchRepository.isAvailable()) {
            return null;
        }
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null || size < 1 ? 10 : Math.min(size, 100);
        try {
            ProgramSearchPage result = programSearchRepository.search(new ProgramSearchQuery(
                    cityId, null, keyword, pageNo, pageSize, "showTime", true));
            return result.records().stream().map(this::toDTO).toList();
        } catch (RuntimeException e) {
            log.warn("Elasticsearch AI 搜索失败，降级 MySQL：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 全量重建索引（管理端接口与启动初始化共用），返回索引文档数。
     */
    public int reindexAll() {
        programSearchRepository.ensureIndex();
        List<Program> programs = programRepository.findAll();
        Map<Long, String> categoryNames = programCategoryRepository.findAll().stream()
                .collect(Collectors.toMap(ProgramCategory::id, ProgramCategory::name, (first, second) -> first));
        List<ProgramSearchDocument> documents = programs.stream()
                .map(program -> toDocument(program, categoryNames.getOrDefault(program.categoryId(), "")))
                .toList();
        programSearchRepository.reindexAll(documents);
        return documents.size();
    }

    /**
     * 单个节目索引（新增/编辑/上下架后调用）。失败只记录日志，不影响主业务。
     */
    public void indexProgram(Program program) {
        if (program == null || !properties.isEnabled() || !programSearchRepository.isAvailable()) {
            return;
        }
        try {
            programSearchRepository.ensureIndex();
            String categoryName = programCategoryRepository.findById(program.categoryId())
                    .map(ProgramCategory::name)
                    .orElse("");
            programSearchRepository.index(toDocument(program, categoryName));
        } catch (RuntimeException e) {
            log.error("同步节目索引失败 programId={}，等待下次重建索引", program.id(), e);
        }
    }

    public void indexProgramById(Long programId) {
        if (programId == null) {
            return;
        }
        programRepository.findById(programId).ifPresent(this::indexProgram);
    }

    public Map<String, Object> status() {
        boolean available = programSearchRepository.isAvailable();
        long documentCount = 0;
        if (available) {
            try {
                documentCount = programSearchRepository.count();
            } catch (RuntimeException e) {
                available = false;
            }
        }
        return Map.of(
                "enabled", properties.isEnabled(),
                "available", available,
                "indexName", properties.getIndexName(),
                "documentCount", documentCount);
    }

    /**
     * 服务启动后初始化索引：索引不存在则创建；开启 reindex-on-startup 或索引为空时全量重建。
     * ES 未就绪不影响服务启动，列表查询会自动降级 MySQL。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void initializeIndexOnStartup() {
        if (!properties.isEnabled() || !programSearchRepository.isAvailable()) {
            log.info("Elasticsearch 搜索未启用或客户端不可用，列表查询使用 MySQL");
            return;
        }
        try {
            programSearchRepository.ensureIndex();
            if (properties.isReindexOnStartup() || programSearchRepository.count() == 0) {
                int count = reindexAll();
                log.info("Elasticsearch 启动初始化完成，索引文档数={}", count);
            }
        } catch (RuntimeException e) {
            log.warn("Elasticsearch 启动初始化失败，搜索将降级 MySQL：{}", e.getMessage());
        }
    }

    private ProgramSearchDocument toDocument(Program program, String categoryName) {
        return new ProgramSearchDocument(
                program.id(),
                textOrEmpty(program.title()),
                textOrEmpty(program.subtitle()),
                program.categoryId(),
                textOrEmpty(categoryName),
                program.areaId(),
                textOrEmpty(program.cityName()),
                textOrEmpty(program.venueName()),
                program.showTime(),
                textOrEmpty(program.posterUrl()),
                textOrEmpty(program.description()),
                program.minPrice(),
                program.maxPrice(),
                program.status());
    }

    private ProgramDTO toDTO(ProgramSearchDocument document) {
        return new ProgramDTO(
                document.id(),
                document.title(),
                document.subtitle(),
                document.categoryId(),
                document.categoryName(),
                document.areaId(),
                document.cityName(),
                document.venueName(),
                document.showTime(),
                document.posterUrl(),
                document.description(),
                document.minPrice(),
                document.maxPrice(),
                document.status());
    }

    private String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
