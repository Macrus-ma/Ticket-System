package com.ticket.program.interfaces.rest;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.ProgramGroupDTO;
import com.ticket.api.program.dto.SeatMapDTO;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.ForbiddenException;
import com.ticket.program.application.ProgramAdminApplicationService;
import com.ticket.program.application.ProgramGroupApplicationService;
import com.ticket.program.application.ProgramQueryService;
import com.ticket.program.application.ProgramSearchApplicationService;
import com.ticket.program.application.ProgramShowTimeApplicationService;
import com.ticket.program.application.SeatApplicationService;
import com.ticket.program.interfaces.assembler.ProgramAssembler;
import com.ticket.program.interfaces.dto.ProgramCardDTO;
import com.ticket.program.interfaces.dto.ProgramCategoryDTO;
import com.ticket.program.interfaces.dto.ProgramGroupSaveRequest;
import com.ticket.program.interfaces.dto.ProgramSaveRequest;
import com.ticket.program.interfaces.dto.ProgramShowTimeSaveRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * 节目公共接口：列表/详情/票档/分类/分组/场次 + 管理端增改与上下架。
 * 只做参数接收、权限判断与响应组装，业务逻辑全部在 application 层。
 */
@Tag(name = "节目服务", description = "节目搜索/详情/票档/座位图/分组/场次，管理端接口以 [管理端] 开头")
@RestController
@RequestMapping("/program")
public class ProgramController {

    private final ProgramQueryService programQueryService;
    private final ProgramAdminApplicationService programAdminApplicationService;
    private final SeatApplicationService seatApplicationService;
    private final ProgramSearchApplicationService programSearchApplicationService;
    private final ProgramGroupApplicationService programGroupApplicationService;
    private final ProgramShowTimeApplicationService programShowTimeApplicationService;
    private final ProgramAssembler programAssembler;

    public ProgramController(ProgramQueryService programQueryService,
                             ProgramAdminApplicationService programAdminApplicationService,
                             SeatApplicationService seatApplicationService,
                             ProgramSearchApplicationService programSearchApplicationService,
                             ProgramGroupApplicationService programGroupApplicationService,
                             ProgramShowTimeApplicationService programShowTimeApplicationService,
                             ProgramAssembler programAssembler) {
        this.programQueryService = programQueryService;
        this.programAdminApplicationService = programAdminApplicationService;
        this.seatApplicationService = seatApplicationService;
        this.programSearchApplicationService = programSearchApplicationService;
        this.programGroupApplicationService = programGroupApplicationService;
        this.programShowTimeApplicationService = programShowTimeApplicationService;
        this.programAssembler = programAssembler;
    }

    @Operation(summary = "分页查询节目列表", description = "Elasticsearch 优先、故障自动降级 MySQL；支持城市/分类/关键字与排序")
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

    @Operation(summary = "查询节目详情", description = "含场馆、开演时间、价格区间、状态；Caffeine + Redis 两级缓存")
    @GetMapping("/programs/{id}")
    public Result<ProgramDTO> getProgram(@PathVariable("id") Long id) {
        return Result.ok(programQueryService.getProgramDetail(id));
    }

    @Operation(summary = "查询节目的票档列表", description = "返回价格、总库存、余票与 categoryId，下单时需要 categoryId")
    @GetMapping("/programs/{id}/categories")
    public Result<List<TicketCategoryDTO>> listCategories(@PathVariable("id") Long id,
                                                          @RequestParam(value = "showTimeId", required = false) Long showTimeId) {
        return Result.ok(programQueryService.listTicketCategories(id, showTimeId));
    }

    /**
     * 座位图：返回票档下全部座位及实时状态（0 未售 / 1 锁定 / 2 已售）。
     * 首次访问会按票档库存懒生成固定布局，不需要单独初始化接口。
     */
    @Operation(summary = "查询座位图", description = "返回座位实时状态：0 未售 / 1 锁定 / 2 已售；首次访问懒生成布局")
    @GetMapping("/programs/{id}/seat-map")
    public Result<SeatMapDTO> getSeatMap(@PathVariable("id") Long id,
                                         @RequestParam("categoryId") Long categoryId,
                                         @RequestParam(value = "showTimeId", required = false) Long showTimeId) {
        return Result.ok(seatApplicationService.getSeatMap(id, categoryId, showTimeId));
    }

    @Operation(summary = "节目分类列表", description = "用于筛选栏，数据来自 d_program_category")
    @GetMapping("/categories")
    public Result<List<ProgramCategoryDTO>> listProgramCategories() {
        List<ProgramCategoryDTO> categories = programQueryService.listProgramCategories().stream()
                .map(programAssembler::toCategoryDTO)
                .toList();
        return Result.ok(categories);
    }

    /**
     * 启用中的节目分组，按 sort 升序。分组是运营配置，直接读库不走缓存。
     */
    @Operation(summary = "启用中的节目分组", description = "按 sort 升序，运营配置直接读库")
    @GetMapping("/groups")
    public Result<List<ProgramGroupDTO>> listProgramGroups() {
        return Result.ok(programGroupApplicationService.listEnabledGroups());
    }

    /**
     * 节目启用中的演出场次，按开演时间升序。场次是增量能力，不在节目详情里返回，
     * 避免改动已有详情接口的响应结构。
     */
    @Operation(summary = "查询节目的演出场次", description = "只返回启用中的场次，按开演时间升序")
    @GetMapping("/programs/{id}/show-times")
    public Result<List<ShowTimeDTO>> listShowTimes(@PathVariable("id") Long id) {
        return Result.ok(programShowTimeApplicationService.listEnabledShowTimes(id));
    }

    @Operation(summary = "[管理端] 新增节目", description = "需要 ADMIN 角色；写库后同步 Elasticsearch 索引")
    @PostMapping("/admin/programs")
    public Result<Long> createProgram(@Valid @RequestBody ProgramSaveRequest request) {
        requireAdmin();
        return Result.ok(programAdminApplicationService.create(programAssembler.toCommand(request)));
    }

    @Operation(summary = "[管理端] 编辑节目", description = "需要 ADMIN 角色；写库后让本机 L1 缓存失效并广播")
    @PutMapping("/admin/programs/{id}")
    public Result<Void> updateProgram(@PathVariable("id") Long id,
                                      @Valid @RequestBody ProgramSaveRequest request) {
        requireAdmin();
        programAdminApplicationService.update(id, programAssembler.toCommand(request));
        return Result.ok();
    }

    @Operation(summary = "[管理端] 节目上下架", description = "status：1 上架 / 0 下架；需要 ADMIN 角色")
    @PostMapping("/admin/programs/{id}/status")
    public Result<Void> changeStatus(@PathVariable("id") Long id,
                                     @RequestParam("status") Integer status) {
        requireAdmin();
        programAdminApplicationService.changeStatus(id, status);
        return Result.ok();
    }

    @Operation(summary = "[管理端] 新增节目分组", description = "需要 ADMIN 角色")
    @PostMapping("/admin/groups")
    public Result<Long> createGroup(@Valid @RequestBody ProgramGroupSaveRequest request) {
        requireAdmin();
        return Result.ok(programGroupApplicationService.create(programAssembler.toCommand(request)));
    }

    @Operation(summary = "[管理端] 编辑节目分组", description = "需要 ADMIN 角色")
    @PutMapping("/admin/groups/{id}")
    public Result<Void> updateGroup(@PathVariable("id") Long id,
                                    @Valid @RequestBody ProgramGroupSaveRequest request) {
        requireAdmin();
        programGroupApplicationService.update(id, programAssembler.toCommand(request));
        return Result.ok();
    }

    @Operation(summary = "[管理端] 分组启用/停用", description = "status：1 启用 / 0 停用；需要 ADMIN 角色")
    @PostMapping("/admin/groups/{id}/status")
    public Result<Void> changeGroupStatus(@PathVariable("id") Long id,
                                          @RequestParam("status") Integer status) {
        requireAdmin();
        programGroupApplicationService.changeStatus(id, status);
        return Result.ok();
    }

    @Operation(summary = "[管理端] 删除节目分组", description = "逻辑删除；需要 ADMIN 角色")
    @DeleteMapping("/admin/groups/{id}")
    public Result<Void> deleteGroup(@PathVariable("id") Long id) {
        requireAdmin();
        programGroupApplicationService.delete(id);
        return Result.ok();
    }

    @Operation(summary = "[管理端] 新增演出场次", description = "需要 ADMIN 角色")
    @PostMapping("/admin/programs/{id}/show-times")
    public Result<Long> createShowTime(@PathVariable("id") Long id,
                                       @Valid @RequestBody ProgramShowTimeSaveRequest request) {
        requireAdmin();
        return Result.ok(programShowTimeApplicationService.create(id, programAssembler.toCommand(request)));
    }

    @Operation(summary = "[管理端] 编辑演出场次", description = "需要 ADMIN 角色")
    @PutMapping("/admin/show-times/{id}")
    public Result<Void> updateShowTime(@PathVariable("id") Long id,
                                       @Valid @RequestBody ProgramShowTimeSaveRequest request) {
        requireAdmin();
        programShowTimeApplicationService.update(id, programAssembler.toCommand(request));
        return Result.ok();
    }

    @Operation(summary = "[管理端] 删除演出场次", description = "逻辑删除；需要 ADMIN 角色")
    @DeleteMapping("/admin/show-times/{id}")
    public Result<Void> deleteShowTime(@PathVariable("id") Long id) {
        requireAdmin();
        programShowTimeApplicationService.delete(id);
        return Result.ok();
    }

    /**
     * 全量重建 Elasticsearch 索引（首次接入或数据修复时使用），返回索引文档数。
     */
    @Operation(summary = "[管理端] 全量重建 ES 索引", description = "首次接入或数据修复时使用，返回索引文档数")
    @PostMapping("/admin/es/reindex")
    public Result<Integer> reindexElasticsearch() {
        requireAdmin();
        return Result.ok(programSearchApplicationService.reindexAll());
    }

    /**
     * ES 搜索状态：是否启用、客户端是否可用、索引名与文档数。
     */
    @Operation(summary = "[管理端] 查询 ES 搜索状态", description = "返回 enabled / available / indexName / documentCount")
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
