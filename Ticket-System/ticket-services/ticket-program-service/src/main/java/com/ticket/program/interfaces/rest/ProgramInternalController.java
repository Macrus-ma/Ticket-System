package com.ticket.program.interfaces.rest;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.Result;
import com.ticket.program.application.ProgramQueryService;
import com.ticket.program.application.StockApplicationService;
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
 * 路径由网关对外屏蔽（/internal/**），服务间通过 Feign + X-Internal-Token 访问。
 */
@RestController
@RequestMapping("/internal/programs")
public class ProgramInternalController {

    private final ProgramQueryService programQueryService;
    private final StockApplicationService stockApplicationService;

    public ProgramInternalController(ProgramQueryService programQueryService,
                                     StockApplicationService stockApplicationService) {
        this.programQueryService = programQueryService;
        this.stockApplicationService = stockApplicationService;
    }

    @GetMapping("/{id}")
    public Result<ProgramDTO> getProgram(@PathVariable("id") Long id) {
        return Result.ok(programQueryService.getProgramDetail(id));
    }

    @GetMapping("/{id}/categories")
    public Result<List<TicketCategoryDTO>> listCategories(@PathVariable("id") Long id) {
        return Result.ok(programQueryService.listTicketCategories(id));
    }

    @GetMapping("/search")
    public Result<List<ProgramDTO>> searchPrograms(
            @RequestParam(value = "cityId", required = false) Long cityId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") Integer page,
            @RequestParam(value = "size", defaultValue = "10") Integer size) {
        return Result.ok(programQueryService.searchPrograms(cityId, keyword, page, size));
    }

    @PostMapping("/stock/deduct")
    public Result<StockDeductResult> deductStock(@RequestBody StockDeductRequest request) {
        return Result.ok(stockApplicationService.deduct(request));
    }

    @PostMapping("/stock/release")
    public Result<Void> releaseStock(@RequestBody StockReleaseRequest request) {
        stockApplicationService.release(request);
        return Result.ok();
    }

    @PostMapping("/stock/confirm")
    public Result<Void> confirmSeats(@RequestBody SeatConfirmRequest request) {
        stockApplicationService.confirmSeats(request.orderNumber());
        return Result.ok();
    }
}
