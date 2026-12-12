package com.ticket.program.application;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.ProgramCategory;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.ProgramCacheRepository;
import com.ticket.program.domain.repository.ProgramCategoryRepository;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.infrastructure.cache.LocalKeyLocks;
import com.ticket.program.infrastructure.cache.ProgramBloomFilter;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * 节目查询用例：列表走 MySQL，详情走 Caffeine + Redis 多级缓存，票档缓存 10 分钟。
 * 列表不作为缓存对象，避免分页组合导致缓存 key 爆炸。
 */
@Service
public class ProgramQueryService {

    /** 排序白名单：只允许前端传这些值，其余按默认开演时间排序 */
    private static final Set<String> ALLOWED_SORTS = Set.of("showTime", "priceAsc", "priceDesc");

    private final ProgramRepository programRepository;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final ProgramCategoryRepository programCategoryRepository;
    private final ProgramCacheRepository programCacheRepository;
    private final ShowTimeResolver showTimes;
    private final ProgramSearchApplicationService programSearchApplicationService;
    private final ProgramBloomFilter programBloomFilter;
    private final LocalKeyLocks localKeyLocks;

    public ProgramQueryService(ProgramRepository programRepository,
                               TicketCategoryRepository ticketCategoryRepository,
                               ProgramCategoryRepository programCategoryRepository,
                               ProgramCacheRepository programCacheRepository,
                               ShowTimeResolver showTimes,
                               ProgramSearchApplicationService programSearchApplicationService,
                               ProgramBloomFilter programBloomFilter,
                               LocalKeyLocks localKeyLocks) {
        this.programRepository = programRepository;
        this.ticketCategoryRepository = ticketCategoryRepository;
        this.programCategoryRepository = programCategoryRepository;
        this.programCacheRepository = programCacheRepository;
        this.showTimes = showTimes;
        this.programSearchApplicationService = programSearchApplicationService;
        this.programBloomFilter = programBloomFilter;
        this.localKeyLocks = localKeyLocks;
    }

    public PageResult<ProgramDTO> pagePrograms(Long cityId, Long categoryId, String keyword,
                                               Integer page, Integer size, String sort) {
        int pageNo = normalizePage(page);
        int pageSize = normalizeSize(size);
        String sortKey = ALLOWED_SORTS.contains(sort) ? sort : "showTime";

        // 搜索优先走 Elasticsearch；ES 未启用/异常时自动降级到数据库 LIKE 查询
        PageResult<ProgramDTO> searchResult = programSearchApplicationService.search(
                cityId, categoryId, keyword, pageNo, pageSize, sortKey);
        if (searchResult != null) {
            return searchResult;
        }

        long total = programRepository.count(cityId, categoryId, keyword);
        if (total == 0) {
            return PageResult.empty(pageNo, pageSize);
        }
        int offset = (pageNo - 1) * pageSize;
        List<Program> programs = programRepository.findPage(cityId, categoryId, keyword, sortKey, offset, pageSize);
        Map<Long, String> categoryNames = loadCategoryNames();
        List<ProgramDTO> records = programs.stream()
                .map(program -> toDTO(program, categoryNames.getOrDefault(program.categoryId(), "")))
                .toList();
        return PageResult.of(records, total, pageNo, pageSize);
    }

    public ProgramDTO getProgramDetail(Long programId) {
        requireId(programId, "节目ID不能为空");
        // 穿透防护第一层：布隆过滤器判定“一定不存在”的 ID 直接返回 404，不打缓存也不打数据库
        if (!programBloomFilter.mightContain(programId)) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
        }
        // 穿透防护第二层：短 TTL 空值缓存，挡住布隆误判或节目被删除后的重复回源
        if (programCacheRepository.isMissing(programId)) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
        }
        Optional<ProgramDTO> cached = programCacheRepository.getDetail(programId);
        if (cached.isPresent()) {
            return cached.get();
        }
        // 击穿防护：同一节目并发未命中时只放一个线程回源，其余线程等锁后直接读缓存
        ReentrantLock lock = localKeyLocks.of("program:detail:" + programId);
        lock.lock();
        try {
            cached = programCacheRepository.getDetail(programId);
            if (cached.isPresent()) {
                return cached.get();
            }
            if (programCacheRepository.isMissing(programId)) {
                throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
            }
            Optional<Program> found = programRepository.findById(programId);
            if (found.isEmpty()) {
                programCacheRepository.markMissing(programId);
                throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
            }
            Program program = found.get();
            ProgramDTO detail = toDTO(program, loadCategoryName(program.categoryId()));
            programCacheRepository.putDetail(detail);
            return detail;
        } finally {
            lock.unlock();
        }
    }

    public List<TicketCategoryDTO> listTicketCategories(Long programId) {
        return listTicketCategories(programId, null);
    }

    public List<TicketCategoryDTO> listTicketCategories(Long programId, Long showTimeId) {
        requireId(programId, "节目ID不能为空");
        Long selected = showTimeId == null ? null : showTimes.resolve(programId, showTimeId).id();
        if (programRepository.findById(programId).isEmpty()) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
        }
        return ticketCategoryRepository.findByProgramId(programId).stream()
                .filter(category -> selected == null || selected.equals(category.showTimeId()))
                .map(this::toDTO).toList();
    }

    public List<ProgramCategory> listProgramCategories() {
        return programCategoryRepository.findAll().stream()
                .filter(category -> category.status() == null || category.status() == 1)
                .toList();
    }

    /**
     * 内部搜索（供 AI 工具）。返回在售且未开演的节目，避免推荐过期演出。
     */
    public List<ProgramDTO> searchPrograms(Long cityId, String keyword, Integer page, Integer size) {
        int pageNo = normalizePage(page);
        int pageSize = normalizeSize(size);
        List<ProgramDTO> searchResult = programSearchApplicationService.searchOnSaleAndUpcoming(
                cityId, keyword, pageNo, pageSize);
        if (searchResult != null) {
            return searchResult;
        }
        int offset = (pageNo - 1) * pageSize;
        List<Program> programs = programRepository.searchOnSale(cityId, keyword, offset, pageSize);
        Map<Long, String> categoryNames = loadCategoryNames();
        return programs.stream()
                .map(program -> toDTO(program, categoryNames.getOrDefault(program.categoryId(), "")))
                .toList();
    }

    private Map<Long, String> loadCategoryNames() {
        return programCategoryRepository.findAll().stream()
                .collect(Collectors.toMap(ProgramCategory::id, ProgramCategory::name, (first, second) -> first));
    }

    private String loadCategoryName(Long categoryId) {
        if (categoryId == null) {
            return "";
        }
        return programCategoryRepository.findById(categoryId)
                .map(ProgramCategory::name)
                .orElse("");
    }

    private ProgramDTO toDTO(Program program, String categoryName) {
        return new ProgramDTO(
                program.id(),
                program.title(),
                program.subtitle(),
                program.categoryId(),
                categoryName,
                program.areaId(),
                program.cityName(),
                program.venueName(),
                program.showTime(),
                program.posterUrl(),
                program.description(),
                program.minPrice(),
                program.maxPrice(),
                program.status()
        );
    }

    private TicketCategoryDTO toDTO(TicketCategory category) {
        return new TicketCategoryDTO(
                category.id(),
                category.programId(),
                category.name(),
                category.price(),
                category.totalStock(),
                category.remainStock(),
                category.status(),
                category.showTimeId()
        );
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

    private void requireId(Long id, String message) {
        if (id == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, message);
        }
    }
}
