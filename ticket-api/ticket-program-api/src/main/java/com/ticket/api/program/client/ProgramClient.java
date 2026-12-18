package com.ticket.api.program.client;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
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

    /** 按 ID 查询节目详情 */
    @GetMapping("/internal/programs/{id}")
    Result<ProgramDTO> getProgram(@PathVariable("id") Long id);

    /** 查询节目下的全部票档 */
    @GetMapping("/internal/programs/{id}/categories")
    Result<List<TicketCategoryDTO>> listCategories(@PathVariable("id") Long id);

    /** 查询节目场次，按开演时间升序返回 */
    @GetMapping("/internal/programs/{id}/show-times")
    Result<List<ShowTimeDTO>> listShowTimes(@PathVariable("id") Long id);

    /** 扣减库存（预扣）：orderNumber 幂等，选座模式下同时锁定座位 */
    @PostMapping("/internal/programs/stock/deduct")
    Result<StockDeductResult> deductStock(@RequestBody StockDeductRequest request);

    /** 释放订单预扣的库存与锁定座位（取消/超时关单/退款时调用） */
    @PostMapping("/internal/programs/stock/release")
    Result<Void> releaseStock(@RequestBody StockReleaseRequest request);

    /** 按操作幂等扣减库存并售出座位（改签/按票占座使用，不影响原订单整单语义） */
    @PostMapping("/internal/programs/stock/ticket-deduct")
    Result<StockDeductResult> deductTicketStock(@RequestBody TicketStockDeductRequest request);

    /** 按操作幂等释放库存并回收座位（按票退票/改签释放使用） */
    @PostMapping("/internal/programs/stock/ticket-release")
    Result<Void> releaseTicketStock(@RequestBody TicketStockReleaseRequest request);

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

    /**
     * 按订单号查询库存流水（对账专用）：返回该订单的扣减/释放摘要，没有流水时返回空列表而不是报错。
     * 对账必须能区分“确实没有流水”和“服务不可用”，所以查不到不做异常处理。
     */
    @GetMapping("/internal/stock-logs/unreleased")
    Result<List<StockLogDTO>> listUnreleased(@RequestParam("through") String through,
                                            @RequestParam("afterTime") String afterTime,
                                            @RequestParam("afterId") long afterId);

    /** 查询订单的库存流水（对账专用） */
    @GetMapping("/internal/stock-logs/{orderNumber}")
    Result<List<StockLogDTO>> listStockLogs(@PathVariable("orderNumber") String orderNumber);
}
