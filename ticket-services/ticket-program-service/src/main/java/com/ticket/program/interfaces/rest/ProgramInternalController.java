package com.ticket.program.interfaces.rest;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.common.core.api.Result;
import com.ticket.program.application.ProgramQueryService;
import com.ticket.program.application.ProgramShowTimeService;
import com.ticket.program.application.StockService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 节目内部接口：必须与 ticket-api 的 ProgramClient 路径、参数一一对应，供 order-service / AI 工具调用。
 * 路径由网关对外屏蔽（/internal/**），服务间通过 Feign + X-Service-Token 访问。
 */
@Tag(name = "内部-节目", description = "服务间调用，必须与 ProgramClient 一致；网关不路由 /internal/**，只能直连本服务")
@RestController
@RequestMapping("/internal/programs")
public class ProgramInternalController {

    private final ProgramQueryService programQueryService;
    private final ProgramShowTimeService programShowTimeService;
    private final StockService stockService;

    public ProgramInternalController(ProgramQueryService programQueryService,
                                     ProgramShowTimeService programShowTimeService,
                                     StockService stockService) {
        this.programQueryService = programQueryService;
        this.programShowTimeService = programShowTimeService;
        this.stockService = stockService;
    }

    @Operation(summary = "节目详情（内部）")
    @GetMapping("/{id}")
    public Result<ProgramDTO> getProgram(@PathVariable("id") Long id) {
        return Result.ok(programQueryService.getProgramDetail(id));
    }

    @Operation(summary = "票档列表（内部）")
    @GetMapping("/{id}/categories")
    public Result<List<TicketCategoryDTO>> listCategories(@PathVariable("id") Long id) {
        return Result.ok(programQueryService.listTicketCategories(id));
    }

    @Operation(summary = "启用中的演出场次（内部）", description = "票务服务改签校验目标场次使用")
    @GetMapping("/{id}/show-times")
    public Result<List<ShowTimeDTO>> listShowTimes(@PathVariable("id") Long id) {
        return Result.ok(programShowTimeService.listEnabledShowTimes(id));
    }

    @Operation(summary = "节目搜索（内部）", description = "供 AI 助手的 Function Calling 使用，不分页返回卡片，直接返回 ProgramDTO 列表")
    @GetMapping("/search")
    public Result<List<ProgramDTO>> searchPrograms(
            @RequestParam(value = "cityId", required = false) Long cityId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") Integer page,
            @RequestParam(value = "size", defaultValue = "10") Integer size) {
        return Result.ok(programQueryService.searchPrograms(cityId, keyword, page, size));
    }

    @Operation(summary = "扣减库存（内部）", description = "Lua 原子扣减；座位模式下校验并锁定座位，返回流水号")
    @PostMapping("/stock/deduct")
    public Result<StockDeductResult> deductStock(
            @Valid
            @RequestBody StockDeductRequest request) {
        return Result.ok(stockService.deduct(request));
    }

    @Operation(summary = "释放库存（内部）", description = "取消/关单/退款时回补余票与座位，按订单号幂等")
    @PostMapping("/stock/release")
    public Result<Void> releaseStock(
            @Valid
            @RequestBody StockReleaseRequest request) {
        stockService.release(request);
        return Result.ok();
    }

    @Operation(summary = "确认座位已售（内部）", description = "支付成功后把锁定座位迁移为已售")
    @PostMapping("/stock/confirm")
    public Result<Void> confirmSeats(
            @Valid
            @RequestBody SeatConfirmRequest request) {
        stockService.confirmSeats(request.orderNumber());
        return Result.ok();
    }

    @Operation(summary = "按票扣减库存（内部）", description = "改签占座使用；按 operationId 幂等，支持同一订单多次扣减")
    @PostMapping("/stock/ticket-deduct")
    public Result<StockDeductResult> deductTicketStock(
            @Valid
            @RequestBody TicketStockDeductRequest request) {
        return Result.ok(stockService.ticketDeduct(request));
    }

    @Operation(summary = "按票释放库存（内部）", description = "按票退票/改签释放使用；按 operationId 幂等，支持同一订单多次部分释放")
    @PostMapping("/stock/ticket-release")
    public Result<Void> releaseTicketStock(
            @Valid
            @RequestBody TicketStockReleaseRequest request) {
        stockService.ticketRelease(request);
        return Result.ok();
    }
}
