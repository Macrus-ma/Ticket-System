package com.ticket.program.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.redis.lock.DistributedLock;
import com.ticket.program.application.command.ProgramSaveCommand;
import com.ticket.program.application.command.TicketCategoryCommand;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.ProgramCacheRepository;
import com.ticket.program.domain.repository.ProgramCategoryRepository;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.infrastructure.cache.ProgramBloomFilter;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 节目管理用例：新增/编辑/上下架。写操作后删除详情与票档缓存（Cache-Aside：先写库再删缓存）。
 */
@Service
public class ProgramAdminApplicationService {

    /** 节目状态：1 在售、2 停售（见 d_program.status 注释） */
    private static final int PROGRAM_STATUS_ON_SALE = 1;
    private static final int PROGRAM_STATUS_OFF_SALE = 2;

    /** 票档状态：1 在售、0 停售（见 d_ticket_category.status 注释） */
    private static final int CATEGORY_STATUS_ON_SALE = 1;
    private static final int CATEGORY_STATUS_OFF_SALE = 0;

    private final ProgramRepository programRepository;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final ProgramCategoryRepository programCategoryRepository;
    private final ProgramCacheRepository programCacheRepository;
    private final ProgramSearchApplicationService programSearchApplicationService;
    private final ProgramBloomFilter programBloomFilter;

    public ProgramAdminApplicationService(ProgramRepository programRepository,
                                          TicketCategoryRepository ticketCategoryRepository,
                                          ProgramCategoryRepository programCategoryRepository,
                                          ProgramCacheRepository programCacheRepository,
                                          ProgramSearchApplicationService programSearchApplicationService,
                                          ProgramBloomFilter programBloomFilter) {
        this.programRepository = programRepository;
        this.ticketCategoryRepository = ticketCategoryRepository;
        this.programCategoryRepository = programCategoryRepository;
        this.programCacheRepository = programCacheRepository;
        this.programSearchApplicationService = programSearchApplicationService;
        this.programBloomFilter = programBloomFilter;
    }

    @Transactional
    public Long create(ProgramSaveCommand command) {
        validateBase(command);
        List<TicketCategoryCommand> categoryCommands = command.categories() == null ? List.of() : command.categories();
        Long programId = SnowflakeIdGenerator.getInstance().nextId();
        List<TicketCategory> categories = buildCategories(programId, categoryCommands);

        BigDecimal minPrice = command.minPrice() == null ? BigDecimal.ZERO : command.minPrice();
        BigDecimal maxPrice = command.maxPrice() == null ? minPrice : command.maxPrice();
        if (!categories.isEmpty()) {
            // 列表展示的最低价/最高价由票档推导，避免管理端手填与票档不一致
            minPrice = categories.stream().map(TicketCategory::price).min(BigDecimal::compareTo).orElse(minPrice);
            maxPrice = categories.stream().map(TicketCategory::price).max(BigDecimal::compareTo).orElse(maxPrice);
        }
        int status = command.status() == null ? PROGRAM_STATUS_ON_SALE : command.status();
        validateProgramStatus(status);

        Program program = new Program(
                programId,
                command.title().trim(),
                textOrEmpty(command.subtitle()),
                command.categoryId(),
                command.areaId(),
                textOrEmpty(command.cityName()),
                textOrEmpty(command.venueName()),
                command.showTime(),
                textOrEmpty(command.posterUrl()),
                textOrEmpty(command.description()),
                minPrice,
                maxPrice,
                status
        );
        programRepository.insert(program);
        if (!categories.isEmpty()) {
            try {
                ticketCategoryRepository.insertBatch(categories);
            } catch (DuplicateKeyException e) {
                // uk_program_name(program_id, name) 冲突：翻译成可展示的中文提示，事务仍会整体回滚
                throw new BusinessException(ResultCode.PARAM_INVALID, "同一节目下票档名称不能重复");
            }
        }
        evictCache(programId);
        // 新节目写入布隆过滤器，避免上线后前几个请求被误判为不存在
        programBloomFilter.add(programId);
        // 写库后同步搜索索引；索引失败只记录日志，不影响节目创建
        programSearchApplicationService.indexProgram(program);
        return programId;
    }

    /** 编辑节目：同一节目的并发编辑/上下架在锁内串行，避免后写覆盖与缓存失效顺序错乱 */
    @DistributedLock(key = "'program:admin:' + #programId", leaseMillis = 10_000, waitMillis = 3_000)
    @Transactional
    public void update(Long programId, ProgramSaveCommand command) {
        validateBase(command);
        Program existing = programRepository.findById(programId)
                .orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND));

        // 编辑只允许改节目基础信息；票档与库存变更必须走独立流程，避免误改已售库存
        BigDecimal minPrice = command.minPrice() == null ? existing.minPrice() : command.minPrice();
        BigDecimal maxPrice = command.maxPrice() == null ? existing.maxPrice() : command.maxPrice();
        if (minPrice == null || maxPrice == null || maxPrice.compareTo(minPrice) < 0) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "最高票价不能低于最低票价");
        }
        int status = command.status() == null ? existing.status() : command.status();
        validateProgramStatus(status);

        Program updated = new Program(
                programId,
                command.title().trim(),
                command.subtitle() == null ? existing.subtitle() : command.subtitle(),
                command.categoryId(),
                command.areaId(),
                command.cityName() == null ? existing.cityName() : command.cityName(),
                command.venueName() == null ? existing.venueName() : command.venueName(),
                command.showTime(),
                command.posterUrl() == null ? existing.posterUrl() : command.posterUrl(),
                command.description() == null ? existing.description() : command.description(),
                minPrice,
                maxPrice,
                status
        );
        programRepository.update(updated);
        evictCache(programId);
        programSearchApplicationService.indexProgram(updated);
    }

    @DistributedLock(key = "'program:admin:' + #programId", leaseMillis = 10_000, waitMillis = 3_000)
    @Transactional
    public void changeStatus(Long programId, Integer status) {
        if (programId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "节目ID不能为空");
        }
        validateProgramStatus(status);
        boolean updated = programRepository.updateStatus(programId, status);
        if (!updated) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND, "节目不存在或已被删除");
        }
        // 停售时保留余票 hash：重新上架后无需重新装填，扣减接口会校验节目状态
        evictCache(programId);
        programSearchApplicationService.indexProgramById(programId);
    }

    private void validateBase(ProgramSaveCommand command) {
        if (command == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "节目信息不能为空");
        }
        if (!StringUtils.hasText(command.title())) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "节目名称不能为空");
        }
        if (command.categoryId() == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "节目分类不能为空");
        }
        if (command.areaId() == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "城市ID不能为空");
        }
        if (command.showTime() == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "开演时间不能为空");
        }
        programCategoryRepository.findById(command.categoryId())
                .orElseThrow(() -> new BusinessException(ResultCode.PARAM_INVALID, "节目分类不存在"));
    }

    private List<TicketCategory> buildCategories(Long programId, List<TicketCategoryCommand> commands) {
        List<TicketCategory> categories = new ArrayList<>(commands.size());
        for (TicketCategoryCommand command : commands) {
            if (command == null || !StringUtils.hasText(command.name())) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档名称不能为空");
            }
            if (command.price() == null || command.price().compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档价格必须大于 0");
            }
            if (command.totalStock() == null || command.totalStock() < 0) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档总库存不能小于 0");
            }
            int totalStock = command.totalStock();
            int remainStock = command.remainStock() == null ? totalStock : command.remainStock();
            if (remainStock < 0 || remainStock > totalStock) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档余量必须在 0~总库存之间");
            }
            int status = command.status() == null ? CATEGORY_STATUS_ON_SALE : command.status();
            if (status != CATEGORY_STATUS_ON_SALE && status != CATEGORY_STATUS_OFF_SALE) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档状态只支持 1 在售 / 0 停售");
            }
            categories.add(new TicketCategory(
                    SnowflakeIdGenerator.getInstance().nextId(),
                    programId,
                    command.name().trim(),
                    command.price(),
                    totalStock,
                    remainStock,
                    0,
                    status
            ));
        }
        return categories;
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

    private String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
