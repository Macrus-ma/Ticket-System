package com.ticket.api.program.client;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 节目服务内部接口：详情、票档、库存扣减/释放、座位确认。
 */
@FeignClient(name = "ticket-program-service")
public interface ProgramClient {

    @GetMapping("/internal/programs/{id}")
    Result<ProgramDTO> getProgram(@PathVariable("id") Long id);

    @GetMapping("/internal/programs/{id}/categories")
    Result<List<TicketCategoryDTO>> listCategories(@PathVariable("id") Long id);

    @PostMapping("/internal/programs/stock/deduct")
    Result<StockDeductResult> deductStock(@RequestBody StockDeductRequest request);

    @PostMapping("/internal/programs/stock/release")
    Result<Void> releaseStock(@RequestBody StockReleaseRequest request);

    /**
     * 支付成功后把锁定座位迁移为已售（不改变余票，余票在下单时已扣）。
     */
    @PostMapping("/internal/programs/stock/confirm")
    Result<Void> confirmSeats(@RequestBody SeatConfirmRequest request);

    /**
     * 供 AI 助手按城市/关键字检索节目。page 从 1 开始。
     */
    @GetMapping("/internal/programs/search")
    Result<List<ProgramDTO>> searchPrograms(@RequestParam("cityId") Long cityId,
                                            @RequestParam("keyword") String keyword,
                                            @RequestParam("page") Integer page,
                                            @RequestParam("size") Integer size);
}
