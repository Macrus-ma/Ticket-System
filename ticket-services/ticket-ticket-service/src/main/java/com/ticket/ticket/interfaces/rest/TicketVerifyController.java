package com.ticket.ticket.interfaces.rest;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.Result;
import com.ticket.ticket.application.TicketVerificationService;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketVerifyLog;
import com.ticket.ticket.interfaces.dto.RevokeTicketRequest;
import com.ticket.ticket.interfaces.dto.VerifyTicketRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 核销台接口：扫码/输入票码 + 观演人姓名与证件后 4 位核销；管理员可在限定条件内撤销核销。
 */
@Tag(name = "票务服务-核销", description = "现场实名核销、撤销核销与核销记录")
@RestController
@RequestMapping("/ticket")
public class TicketVerifyController {

    private final TicketVerificationService verificationService;

    public TicketVerifyController(TicketVerificationService verificationService) {
        this.verificationService = verificationService;
    }

    @Operation(summary = "实名核销", description = "核销员/管理员调用；推荐提交二维码内容（服务端验签），也可手工票码；必须校验姓名与证件后4位")
    @PostMapping("/verify")
    public Result<VerifyResultView> verify(@Valid @RequestBody VerifyTicketRequest request,
                                           @RequestHeader(value = "X-Client-Ip", required = false) String clientIp) {
        TicketVerificationService.VerifiedTicket result = verificationService.verify(
                request.qrContent(), request.ticketCode(), request.holderName(), request.idLast4(), clientIp);
        Ticket ticket = result.ticket();
        return Result.ok(new VerifyResultView(ticket.ticketCode(), ticket.orderNumber(), ticket.programTitle(),
                ticket.venueName(), ticket.categoryName(), ticket.seatInfo(), ticket.holderName(),
                ticket.showTime(), result.verifiedAt()));
    }

    @Operation(summary = "撤销核销", description = "仅 ADMIN；必须在开演前且距原核销不超过 30 分钟，写审计日志，不恢复限购额度")
    @PostMapping("/verify/revoke")
    public Result<RevokeResultView> revoke(@Valid @RequestBody RevokeTicketRequest request,
                                           @RequestHeader(value = "X-Client-Ip", required = false) String clientIp) {
        TicketVerificationService.RevokedTicket result = verificationService.revoke(
                request.qrContent(), request.ticketCode(), request.reason(), clientIp);
        return Result.ok(new RevokeResultView(result.ticket().ticketCode(), result.ticket().orderNumber(),
                result.revokedAt(), result.reason()));
    }

    @Operation(summary = "核销记录", description = "核销员只看自己的记录；管理员可按操作人筛选，支持票码与结果筛选")
    @GetMapping("/verify/records")
    public Result<PageResult<VerifyLogView>> records(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestParam(value = "ticketCode", required = false) String ticketCode,
            @RequestParam(value = "result", required = false) String result,
            @RequestParam(value = "operatorId", required = false) Long operatorId) {
        PageResult<TicketVerifyLog> logs = verificationService.records(ticketCode, result, operatorId, page, size);
        return Result.ok(PageResult.of(logs.records().stream().map(this::toLogView).toList(),
                logs.total(), logs.page(), logs.size()));
    }

    private VerifyLogView toLogView(TicketVerifyLog log) {
        return new VerifyLogView(log.id(), log.ticketId(), log.ticketCode(), log.orderNumber(),
                log.operatorId(), log.action(), log.result(), log.failureCode(), log.reason(),
                log.relatedLogId(), log.clientIp(), log.createTime());
    }

    public record VerifyResultView(
            String ticketCode,
            String orderNumber,
            String programTitle,
            String venueName,
            String categoryName,
            String seatInfo,
            String holderName,
            LocalDateTime showTime,
            LocalDateTime verifiedAt) {
    }

    public record RevokeResultView(
            String ticketCode,
            String orderNumber,
            LocalDateTime revokedAt,
            String reason) {
    }

    public record VerifyLogView(
            Long id,
            Long ticketId,
            String ticketCode,
            String orderNumber,
            Long operatorId,
            Integer action,
            String result,
            String failureCode,
            String reason,
            Long relatedLogId,
            String clientIp,
            LocalDateTime createTime) {
    }
}
