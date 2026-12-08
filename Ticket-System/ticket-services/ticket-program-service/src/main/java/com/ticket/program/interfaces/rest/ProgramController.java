package com.ticket.program.interfaces.rest;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatMapDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.ForbiddenException;
import com.ticket.program.application.ProgramAdminApplicationService;
import com.ticket.program.application.ProgramQueryService;
import com.ticket.program.application.ProgramSearchApplicationService;
import com.ticket.program.application.SeatApplicationService;
import com.ticket.program.interfaces.assembler.ProgramAssembler;
import com.ticket.program.interfaces.dto.ProgramCardDTO;
import com.ticket.program.interfaces.dto.ProgramCategoryDTO;
import com.ticket.program.interfaces.dto.ProgramSaveRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 节目公共接口：列表/详情/票档/分类 + 管理端增改与上下架。
 * 只做参数接收、权限判断与响应组装，业务逻辑全部在 application 层。
 */
@RestController
@RequestMapping("/program")
public class ProgramController {

    private final ProgramQueryService programQueryService;
    private final ProgramAdminApplicationService programAdminApplicationService;
    private final SeatApplicationService seatApplicationService;
    private final ProgramSearchApplicationService programSearchApplicationService;
    private final ProgramAssembler programAssembler;

    public ProgramController(ProgramQueryService programQueryService,
                             ProgramAdminApplicationService programAdminApplicationService,
                             SeatApplicationService seatApplicationService,
                             ProgramSearchApplicationService programSearchApplicationService,
                             ProgramAssembler programAssembler) {
        this.programQueryService = programQueryService;
        this.programAdminApplicationService = programAdminApplicationService;
        this.seatApplicationService = seatApplicationService;
        this.programSearchApplicationService = programSearchApplicationService;
        this.programAssembler = programAssembler;
    }

    @GetMapping("/programs")
    public Result<PageResult<ProgramCardDTO>> pagePrograms(
            @RequestParam(value = "cityId", required = false) Long cityId,
            @RequestParam(value = "categoryId", required = false) Long categoryId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") Integer page,
            @RequestParam(value = "size", defaultValue = "10") Integer size,
            @RequestParam(value = "sort", defaultValue = "showTime") String sort) {
        PageResult<ProgramDTO> result = programQueryService.pagePrograms(cityId, categoryId, keyword, page, size, sort);
        List<ProgramCardDTO> cards = result.records().stream()
                .map(programAssembler::toCard)
                .toList();
        return Result.ok(PageResult.of(cards, result.total(), result.page(), result.size()));
    }

    @GetMapping("/programs/{id}")
    public Result<ProgramDTO> getProgram(@PathVariable("id") Long id) {
        return Result.ok(programQueryService.getProgramDetail(id));
    }

    @GetMapping("/programs/{id}/categories")
    public Result<List<TicketCategoryDTO>> listCategories(@PathVariable("id") Long id) {
        return Result.ok(programQueryService.listTicketCategories(id));
    }

    /**
     * 座位图：返回票档下全部座位及实时状态（0 未售 / 1 锁定 / 2 已售）。
     * 首次访问会按票档库存懒生成固定布局，不需要单独初始化接口。
     */
    @GetMapping("/programs/{id}/seat-map")
    public Result<SeatMapDTO> getSeatMap(@PathVariable("id") Long id,
                                         @RequestParam("categoryId") Long categoryId) {
        return Result.ok(seatApplicationService.getSeatMap(id, categoryId));
    }

    @GetMapping("/categories")
    public Result<List<ProgramCategoryDTO>> listProgramCategories() {
        List<ProgramCategoryDTO> categories = programQueryService.listProgramCategories().stream()
                .map(programAssembler::toCategoryDTO)
                .toList();
        return Result.ok(categories);
    }

    @PostMapping("/admin/programs")
    public Result<Long> createProgram(@Valid @RequestBody ProgramSaveRequest request) {
        requireAdmin();
        return Result.ok(programAdminApplicationService.create(programAssembler.toCommand(request)));
    }

    @PutMapping("/admin/programs/{id}")
    public Result<Void> updateProgram(@PathVariable("id") Long id,
                                      @Valid @RequestBody ProgramSaveRequest request) {
        requireAdmin();
        programAdminApplicationService.update(id, programAssembler.toCommand(request));
        return Result.ok();
    }

    @PostMapping("/admin/programs/{id}/status")
    public Result<Void> changeStatus(@PathVariable("id") Long id,
                                     @RequestParam("status") Integer status) {
        requireAdmin();
        programAdminApplicationService.changeStatus(id, status);
        return Result.ok();
    }

    /**
     * 全量重建 Elasticsearch 索引（首次接入或数据修复时使用），返回索引文档数。
     */
    @PostMapping("/admin/es/reindex")
    public Result<Integer> reindexElasticsearch() {
        requireAdmin();
        return Result.ok(programSearchApplicationService.reindexAll());
    }

    /**
     * ES 搜索状态：是否启用、客户端是否可用、索引名与文档数。
     */
    @GetMapping("/admin/es/status")
    public Result<Map<String, Object>> elasticsearchStatus() {
        requireAdmin();
        return Result.ok(programSearchApplicationService.status());
    }

    /**
     * 网关负责 JWT 校验并注入角色；服务内再校验一次，避免绕过网关直连时管理接口裸奔。
     */
    private void requireAdmin() {
        if (!UserContext.isAdmin()) {
            throw new ForbiddenException("管理端接口需要 ADMIN 角色");
        }
    }
}
