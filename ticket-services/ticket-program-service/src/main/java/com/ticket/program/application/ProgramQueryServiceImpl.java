package com.ticket.program.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.application.ShowTimeResolver;
import com.ticket.program.application.converter.ProgramReadConverter;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.ProgramCategory;
import com.ticket.program.domain.repository.ProgramCacheRepository;
import com.ticket.program.domain.repository.ProgramCategoryRepository;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.infrastructure.cache.LocalKeyLocks;
import com.ticket.program.infrastructure.cache.ProgramBloomFilter;
import com.ticket.program.infrastructure.cache.ProgramListCacheKey;
import com.ticket.program.application.ProgramQueryService;
import com.ticket.program.application.ProgramSearchService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * 节目查询用例：列表走 ES/MySQL 并带极短 TTL 的有界本地缓存，详情走 Caffeine + Redis 多级缓存，票档缓存 10 分钟。
 */
@Service
public class ProgramQueryServiceImpl implements ProgramQueryService {

    /** 排序白名单：只允许前端传这些值，其余按默认开演时间排序 */
    private static final Set<String> ALLOWED_SORTS = Set.of("showTime", "priceAsc", "priceDesc");

    /** 分类启用状态（见 d_program_category.status 注释），筛选栏只展示启用分类 */
    private static final int CATEGORY_STATUS_ENABLED = 1;

    private final ProgramRepository programRepository;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final ProgramCategoryRepository programCategoryRepository;
    private final ProgramCacheRepository programCacheRepository;
    private final ShowTimeResolver showTimes;
    private final ProgramSearchService programSearchService;
    private final ProgramBloomFilter programBloomFilter;
    private final LocalKeyLocks localKeyLocks;
    private final Cache<ProgramListCacheKey, PageResult<ProgramDTO>> programListCache;

    private final ProgramReadConverter programReadConverter;

    public ProgramQueryServiceImpl(ProgramRepository programRepository,
                               TicketCategoryRepository ticketCategoryRepository,
                               ProgramCategoryRepository programCategoryRepository,
                               ProgramCacheRepository programCacheRepository,
                               ShowTimeResolver showTimes,
                               ProgramSearchService programSearchService,
                               ProgramBloomFilter programBloomFilter,
                               LocalKeyLocks localKeyLocks,
                               @Qualifier("programListLocalCache")
                               Cache<ProgramListCacheKey, PageResult<ProgramDTO>> programListCache,
                               ProgramReadConverter programReadConverter) {
        this.programRepository = programRepository;
        this.programReadConverter = programReadConverter;
        this.ticketCategoryRepository = ticketCategoryRepository;
        this.programCategoryRepository = programCategoryRepository;
        this.programCacheRepository = programCacheRepository;
        this.showTimes = showTimes;
        this.programSearchService = programSearchService;
        this.programBloomFilter = programBloomFilter;
        this.localKeyLocks = localKeyLocks;
        this.programListCache = programListCache;
    }

    @Override
    public PageResult<ProgramDTO> pagePrograms(Long cityId, Long categoryId, String keyword,
                                               Integer page, Integer size, String sort) {
        int pageNo = normalizePage(page);
        int pageSize = normalizeSize(size);
        String sortKey = ALLOWED_SORTS.contains(sort) ? sort : "showTime";

        // 搜索优先走 Elasticsearch；ES 未启用/异常时自动降级到数据库 LIKE 查询
        ProgramListCacheKey cacheKey = new ProgramListCacheKey(cityId, categoryId, keyword, pageNo, pageSize, sortKey);
        PageResult<ProgramDTO> cached = programListCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        PageResult<ProgramDTO> result = programSearchService.search(cityId, categoryId, keyword, pageNo, pageSize, sortKey).
                orElseGet(() -> pageProgramsFromDatabase(cityId, categoryId, keyword, sortKey, pageNo, pageSize));
        programListCache.put(cacheKey, result);
        return result;
    }

    private PageResult<ProgramDTO> pageProgramsFromDatabase(Long cityId, Long categoryId, String keyword,
                                                            String sortKey, int pageNo, int pageSize) {
        long total = programRepository.count(cityId, categoryId, keyword);
        if (total == 0) {
            return PageResult.empty(pageNo, pageSize);
        }
        int offset = (pageNo - 1) * pageSize;
        List<Program> programs = programRepository.findPage(cityId, categoryId, keyword, sortKey, offset, pageSize);
        Map<Long, String> categoryNames = loadCategoryNames();
        List<ProgramDTO> records = programs.stream().
                map(program -> programReadConverter.toDTO(program, categoryNames.getOrDefault(program.categoryId(), ""))).
                toList();
        return PageResult.of(records, total, pageNo, pageSize);
    }

    @Override
    public ProgramDTO getProgramDetail(Long programId) {
        // programId 由 Controller 路径参数保证非空，这里不再重复判空
        // 穿透防护第一层：布隆过滤器判定“一定不存在”的 ID 直接返回 404，不打缓存也不打数据库
        if (!programBloomFilter.mightContain(programId)) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
        }
        // 穿透防护第二层：短 TTL 空值缓存，挡住布隆误判或节目被删除后的重复回源
        if (programCacheRepository.isMissing(programId)) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
        }
        return programCacheRepository.getDetail(programId).
                orElseGet(() -> loadDetailUnderLock(programId));
    }

    /** 击穿防护：同一节目并发未命中时只放一个线程回源，其余线程等锁后直接读缓存 */
    private ProgramDTO loadDetailUnderLock(Long programId) {
        ReentrantLock lock = localKeyLocks.of("program:detail:" + programId);
        lock.lock();
        try {
            return programCacheRepository.getDetail(programId).
                    orElseGet(() -> {
                        if (programCacheRepository.isMissing(programId)) {
                            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
                        }
                        Program program = programRepository.findById(programId).orElseGet(() -> {
                            // 库里确实没有：标记空值缓存后 404，短 TTL 内不再重复回源
                            programCacheRepository.markMissing(programId);
                            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
                        });
                        ProgramDTO detail = programReadConverter.toDTO(program, loadCategoryName(program.categoryId()));
                        programCacheRepository.putDetail(detail);
                        return detail;
                    });
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<TicketCategoryDTO> listTicketCategories(Long programId) {
        return listTicketCategories(programId, null);
    }

    @Override
    public List<TicketCategoryDTO> listTicketCategories(Long programId, Long showTimeId) {
        Long selected = showTimeId == null ? null : showTimes.resolve(programId, showTimeId).id();
        if (programRepository.findById(programId).isEmpty()) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
        }
        return ticketCategoryRepository.findByProgramId(programId, selected).stream().
                map(programReadConverter::toDTO).toList();
    }

    @Override
    public List<ProgramCategory> listProgramCategories() {
        return programCategoryRepository.findAll().stream().
                filter(category -> Integer.valueOf(CATEGORY_STATUS_ENABLED).equals(category.status())).
                toList();
    }

    /**
     * 内部搜索（供 AI 工具）。返回在售且未开演的节目，避免推荐过期演出。
     */
    @Override
    public List<ProgramDTO> searchPrograms(Long cityId, String keyword, Integer page, Integer size) {
        int pageNo = normalizePage(page);
        int pageSize = normalizeSize(size);
        return programSearchService.searchOnSaleAndUpcoming(cityId, keyword, pageNo, pageSize).
                orElseGet(() -> searchOnSaleFromDatabase(cityId, keyword, pageNo, pageSize));
    }

    private List<ProgramDTO> searchOnSaleFromDatabase(Long cityId, String keyword, int pageNo, int pageSize) {
        int offset = (pageNo - 1) * pageSize;
        List<Program> programs = programRepository.searchOnSale(cityId, keyword, offset, pageSize);
        Map<Long, String> categoryNames = loadCategoryNames();
        return programs.stream().
                map(program -> programReadConverter.toDTO(program, categoryNames.getOrDefault(program.categoryId(), ""))).
                toList();
    }

    private Map<Long, String> loadCategoryNames() {
        return programCategoryRepository.findAll().stream().
                collect(Collectors.toMap(ProgramCategory::id, ProgramCategory::name, (first, second) -> first));
    }

    private String loadCategoryName(Long categoryId) {
        return Optional.ofNullable(categoryId).
                flatMap(programCategoryRepository::findById).
                map(ProgramCategory::name).
                orElse("");
    }

    private int normalizePage(Integer page) {
        return page == null || page < 1 ? 1 : page;
    }

    private int normalizeSize(Integer size) {
        if (size == null || size < 1) {
            return 10;
        }
        return Math.min(size, CommonConstants.MAX_PAGE_SIZE);
    }
}
