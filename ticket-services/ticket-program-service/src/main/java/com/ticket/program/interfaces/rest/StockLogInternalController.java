package com.ticket.program.interfaces.rest;

import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.common.core.api.Result;
import com.ticket.program.application.StockLogQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 库存流水内部接口，供订单服务做「库存-订单-支付」三方对账。
 * <p>
 * 路径放在 /internal/** 下：网关只路由 /api/**，外部无法直接访问；
 * common-web 的 ServiceIdentityFilter 校验 X-Service-Token，和现有 ProgramInternalController 一致。
 * </p>
 */
@Tag(name = "内部-库存流水", description = "三方对账用；网关不路由 /internal/**，只能直连本服务")
@Validated
@RestController
@RequestMapping("/internal/stock-logs")
public class StockLogInternalController {

    private final StockLogQueryService stockLogQueryService;

    public StockLogInternalController(StockLogQueryService stockLogQueryService) {
        this.stockLogQueryService = stockLogQueryService;
    }

    @GetMapping("/unreleased")
    public Result<List<StockLogDTO>> listUnreleased(
            @RequestParam("through")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime through,
            @RequestParam("afterTime")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime afterTime,
            @RequestParam("afterId") long afterId) {
        return Result.ok(stockLogQueryService.listUnreleased(through, afterTime, afterId));
    }

    @Operation(summary = "按订单号查库存流水（内部）", description = "返回扣减/释放流水，供订单服务校验库存与订单是否一致")
    @GetMapping("/{orderNumber}")
    public Result<List<StockLogDTO>> listByOrderNumber(
            @PathVariable("orderNumber")
            @NotBlank(message = "订单号不能为空") String orderNumber) {
        return Result.ok(stockLogQueryService.listByOrderNumber(orderNumber));
    }
}
