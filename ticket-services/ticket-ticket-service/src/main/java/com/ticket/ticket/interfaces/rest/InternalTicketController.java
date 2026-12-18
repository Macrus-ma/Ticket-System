package com.ticket.ticket.interfaces.rest;

import com.ticket.api.ticket.dto.PurchaseAdmissionCommand;
import com.ticket.api.ticket.dto.PurchaseAdmissionResult;
import com.ticket.common.core.api.Result;
import com.ticket.ticket.application.PurchaseAdmissionService;
import com.ticket.ticket.application.TicketQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 票务服务内部接口，只允许其他服务通过服务身份调用，网关不暴露 /internal/**。
 */
@Tag(name = "内部-票务", description = "下单准入与额度释放，仅供订单服务调用")
@RestController
@RequestMapping("/internal/tickets")
public class InternalTicketController {

    private final PurchaseAdmissionService admissionService;
    private final TicketQueryService ticketQueryService;

    public InternalTicketController(PurchaseAdmissionService admissionService,
                                    TicketQueryService ticketQueryService) {
        this.admissionService = admissionService;
        this.ticketQueryService = ticketQueryService;
    }

    @Operation(summary = "下单准入", description = "风控评估 + 验证码校验 + 实名限购额度预占，按订单号幂等")
    @PostMapping("/purchase-admissions")
    public Result<PurchaseAdmissionResult> admit(@Valid @RequestBody PurchaseAdmissionCommand command) {
        return Result.ok(admissionService.admit(command));
    }

    @Operation(summary = "释放额度预占", description = "取消/超时/补偿失败时调用；只释放未支付的占位，按订单号幂等")
    @PostMapping("/purchase-admissions/{orderNumber}/release")
    public Result<Void> release(@PathVariable("orderNumber") String orderNumber) {
        admissionService.release(orderNumber);
        return Result.ok();
    }

    @Operation(summary = "查询订单是否已出票（内部）", description = "供支付服务旧整单退款入口做前置校验")
    @GetMapping("/orders/{orderNumber}/issued")
    public Result<Boolean> hasTickets(@PathVariable("orderNumber") String orderNumber) {
        return Result.ok(ticketQueryService.hasTickets(orderNumber));
    }
}
