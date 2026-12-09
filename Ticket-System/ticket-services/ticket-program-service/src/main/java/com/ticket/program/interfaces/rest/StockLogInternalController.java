package com.ticket.program.interfaces.rest;

import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.common.core.api.Result;
import com.ticket.program.application.StockLogQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 库存流水内部接口，供订单服务做「库存-订单-支付」三方对账。
 * <p>
 * 路径放在 /internal/** 下：网关只路由 /api/**，外部无法直接访问；
 * common-web 的 InternalTokenFilter 会额外校验 X-Internal-Token，和现有 ProgramInternalController 一致。
 * </p>
 */
@RestController
@RequestMapping("/internal/stock-logs")
public class StockLogInternalController {

    private final StockLogQueryService stockLogQueryService;

    public StockLogInternalController(StockLogQueryService stockLogQueryService) {
        this.stockLogQueryService = stockLogQueryService;
    }

    @GetMapping("/{orderNumber}")
    public Result<List<StockLogDTO>> listByOrderNumber(@PathVariable("orderNumber") String orderNumber) {
        return Result.ok(stockLogQueryService.listByOrderNumber(orderNumber));
    }
}
