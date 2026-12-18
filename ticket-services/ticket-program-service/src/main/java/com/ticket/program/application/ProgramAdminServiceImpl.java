package com.ticket.program.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.redis.lock.DistributedLock;
import com.ticket.program.application.command.ProgramSaveCommand;
import com.ticket.program.application.converter.ProgramWriteConverter;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.ProgramShowTime;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.ProgramCacheRepository;
import com.ticket.program.domain.repository.ProgramCategoryRepository;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.ProgramShowTimeRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.infrastructure.cache.ProgramBloomFilter;
import com.ticket.program.application.ProgramAdminService;
import com.ticket.program.application.ProgramSearchService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * 节目管理用例：新增/编辑/上下架。写操作后删除详情与票档缓存（Cache-Aside：先写库再删缓存）。
 */
@Service
public class ProgramAdminServiceImpl implements ProgramAdminService {

    /** 节目状态：1 在售、2 停售（见 d_program.status 注释） */
    private static final int PROGRAM_STATUS_ON_SALE = 1;
    private static final int PROGRAM_STATUS_OFF_SALE = 2;

    private final ProgramRepository programRepository;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final ProgramCategoryRepository programCategoryRepository;
    private final ProgramCacheRepository programCacheRepository;
    private final ProgramSearchService programSearchService;
    private final ProgramBloomFilter programBloomFilter;
    private final ProgramShowTimeRepository showTimes;
    private final ProgramWriteConverter programWriteConverter;
    private final TicketCategoryFactory ticketCategoryFactory;

    ProgramAdminServiceImpl(ProgramRepository programRepository,
                                   TicketCategoryRepository ticketCategoryRepository,
                                   ProgramCategoryRepository programCategoryRepository,
                                   ProgramCacheRepository programCacheRepository,
                                   ProgramSearchService programSearchService,
                                   ProgramBloomFilter programBloomFilter,
                                   ProgramShowTimeRepository showTimes,
                                   ProgramWriteConverter programWriteConverter,
                                   TicketCategoryFactory ticketCategoryFactory) {
        this.programRepository = programRepository;
        this.ticketCategoryRepository = ticketCategoryRepository;
        this.programCategoryRepository = programCategoryRepository;
        this.programCacheRepository = programCacheRepository;
        this.programSearchService = programSearchService;
        this.programBloomFilter = programBloomFilter;
        this.showTimes = showTimes;
        this.programWriteConverter = programWriteConverter;
        this.ticketCategoryFactory = ticketCategoryFactory;
    }

    @Transactional
    @Override
    public Long create(ProgramSaveCommand command) {
        requireProgramCategory(command.categoryId());
        Long programId = SnowflakeIdGenerator.getInstance().nextId();
        Long showTimeId = SnowflakeIdGenerator.getInstance().nextId();
        List<TicketCategory> categories = ticketCategoryFactory.build(programId, showTimeId, command.categories());

        BigDecimal defaultMinPrice = Objects.requireNonNullElse(command.minPrice(), BigDecimal.ZERO);
        // 有票档时以票档价格为准。
        BigDecimal minPrice = categories.stream().map(TicketCategory::price).
                min(BigDecimal::compareTo).orElse(defaultMinPrice);
        BigDecimal maxPrice = categories.stream().map(TicketCategory::price).
                max(BigDecimal::compareTo).orElse(Objects.requireNonNullElse(command.maxPrice(), defaultMinPrice));
        int status = Objects.requireNonNullElse(command.status(), PROGRAM_STATUS_ON_SALE);
        validateProgramStatus(status);

        Program program = programWriteConverter.create(command, programId, minPrice, maxPrice, status);
        programRepository.insert(program);
        showTimes.insert(new ProgramShowTime(showTimeId, programId, command.showTime(), 1));
        if (!categories.isEmpty()) {
            try {
                ticketCategoryRepository.insertBatch(categories);
            } catch (DuplicateKeyException e) {
                // uk_program_name(program_id, name) 冲突：翻译成可展示的中文提示，事务仍会整体回滚
                throw new BusinessException(ResultCode.PARAM_INVALID, "同一场次下票档名称不能重复");
            }
        }
        evictCache(programId);
        // 新节目写入布隆过滤器，避免上线后前几个请求被误判为不存在
        programBloomFilter.add(programId);
        // 写库后同步搜索索引；索引失败只记录日志，不影响节目创建
        programSearchService.indexProgram(program);
        return programId;
    }

    /** 编辑节目：同一节目的并发编辑/上下架在锁内串行，避免后写覆盖与缓存失效顺序错乱 */
    @DistributedLock(key = "'program:admin:' + #programId", leaseMillis = 10_000, waitMillis = 3_000)
    @Transactional
    @Override
    public void update(Long programId, ProgramSaveCommand command) {
        requireProgramCategory(command.categoryId());
        Program existing = programRepository.findById(programId).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND));

        Program updated = programWriteConverter.edit(existing, command);
        validatePriceRange(updated);
        validateProgramStatus(updated.status());
        programRepository.update(updated);
        evictCache(programId);
        programSearchService.indexProgram(updated);
    }

    @DistributedLock(key = "'program:admin:' + #programId", leaseMillis = 10_000, waitMillis = 3_000)
    @Transactional
    @Override
    public void changeStatus(Long programId, Integer status) {
        // programId 由 Controller 路径参数保证非空，这里只校验状态值域
        validateProgramStatus(status);
        boolean updated = programRepository.updateStatus(programId, status);
        if (!updated) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "节目不存在或已被删除");
        }
        // 停售时保留余票 hash：重新上架后无需重新装填，扣减接口会校验节目状态
        evictCache(programId);
        programSearchService.indexProgramById(programId);
    }

    private void requireProgramCategory(Long categoryId) {
        programCategoryRepository.findById(categoryId).
                orElseThrow(() -> new BusinessException(ResultCode.PARAM_INVALID, "节目分类不存在"));
    }

    private void validateProgramStatus(Integer status) {
        if (status == null || (status != PROGRAM_STATUS_ON_SALE && status != PROGRAM_STATUS_OFF_SALE)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "节目状态只支持 1 在售 / 2 停售");
        }
    }

    private void evictCache(Long programId) {
        programCacheRepository.evictDetail(programId);
        programCacheRepository.evictCategories(programId);
    }

    private void validatePriceRange(Program program) {
        BigDecimal minPrice = program.minPrice();
        BigDecimal maxPrice = program.maxPrice();
        if (minPrice == null || maxPrice == null || maxPrice.compareTo(minPrice) < 0) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "最高票价不能低于最低票价");
        }
    }
}
