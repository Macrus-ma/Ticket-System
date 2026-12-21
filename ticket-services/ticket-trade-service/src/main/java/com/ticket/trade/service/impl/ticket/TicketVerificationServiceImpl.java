package com.ticket.trade.service.impl.ticket;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.config.ticket.TicketProperties;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketVerifyLog;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.repository.ticket.TicketVerifierAssignmentRepository;
import com.ticket.trade.repository.ticket.TicketVerifyLogRepository;
import com.ticket.trade.rule.ticket.TicketQrSigner;
import com.ticket.trade.rule.ticket.TicketVerifyPolicy;
import com.ticket.trade.service.ticket.TicketVerificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;

/**
 * 实名核销与撤销：核销员/管理员角色 + 场次授权，开演前 2 小时至开演后 30 分钟窗口，
 * 校验姓名与证件后 4 位后用条件更新抢占票状态；所有失败都记录审计日志，避免只留成功记录。
 */
@Service
@RequiredArgsConstructor
public class TicketVerificationServiceImpl implements TicketVerificationService {

    private final TicketRepository ticketRepository;
    private final TicketVerifyLogRepository ticketVerifyLogRepository;
    private final TicketVerifierAssignmentRepository ticketVerifierAssignmentRepository;
    private final TicketQrSigner signer;
    private final TicketVerifyPersistenceService ticketVerifyPersistenceService;
    private final TicketProperties properties;

    @Override
    public VerifiedTicket verify(String qrContent, String ticketCode, String holderName, String idLast4,
                                 String clientIp) {
        Long operatorId = UserContext.requireUserId();
        String role = UserContext.getRole();
        String code = resolveCode(qrContent, ticketCode, operatorId, clientIp, true);
        Ticket ticket = ticketRepository.findByTicketCode(code).orElse(null);
        if (ticket == null) {
            fail(code, null, "", operatorId, clientIp, true, TicketVerifyLog.RESULT_NOT_FOUND,
                    String.valueOf(ResultCode.TICKET_NOT_FOUND.getCode()), "电子票不存在",
                    new BusinessException(ResultCode.TICKET_NOT_FOUND));
        }
        LocalDateTime now = LocalDateTime.now();
        if (!"ADMIN".equals(role) && !"CHECKER".equals(role)) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, true,
                    TicketVerifyLog.RESULT_NO_PERMISSION, String.valueOf(ResultCode.FORBIDDEN.getCode()),
                    "当前账号没有核销员或管理员角色",
                    new BusinessException(ResultCode.FORBIDDEN, "当前账号无权核销电子票"));
        }
        if ("CHECKER".equals(role)
                && !ticketVerifierAssignmentRepository.existsActive(operatorId, ticket.getProgramId(), ticket.getShowTimeId())) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, true,
                    TicketVerifyLog.RESULT_NO_PERMISSION, String.valueOf(ResultCode.FORBIDDEN.getCode()),
                    "核销员未获得该场次授权",
                    new BusinessException(ResultCode.FORBIDDEN, "未获得该场次核销授权"));
        }
        if (!TicketVerifyPolicy.withinVerifyWindow(ticket.getShowTime(), now,
                properties.getVerify().getEarlyMinutes(), properties.getVerify().getLateMinutes())) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, true,
                    TicketVerifyLog.RESULT_OUT_OF_WINDOW,
                    String.valueOf(ResultCode.TICKET_VERIFY_OUT_OF_WINDOW.getCode()),
                    "不在可核销时间窗口内",
                    new BusinessException(ResultCode.TICKET_VERIFY_OUT_OF_WINDOW));
        }
        if (Objects.equals(ticket.getStatus(), Ticket.STATUS_USED)) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, true,
                    TicketVerifyLog.RESULT_ALREADY_USED, String.valueOf(ResultCode.TICKET_ALREADY_USED.getCode()),
                    "电子票已核销", new BusinessException(ResultCode.TICKET_ALREADY_USED));
        }
        if (!Objects.equals(ticket.getStatus(), Ticket.STATUS_VALID)) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, true,
                    TicketVerifyLog.RESULT_INVALID_STATUS, String.valueOf(ResultCode.TICKET_STATUS_INVALID.getCode()),
                    "电子票当前状态不可核销", new BusinessException(ResultCode.TICKET_STATUS_INVALID));
        }
        boolean infoMatched = Objects.equals(trim(ticket.getHolderName()), trim(holderName))
                && Objects.equals(trim(ticket.getIdLast4()), trim(idLast4));
        if (!infoMatched) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, true,
                    TicketVerifyLog.RESULT_ID_MISMATCH,
                    String.valueOf(ResultCode.TICKET_VERIFY_INFO_MISMATCH.getCode()),
                    "姓名或证件后4位与票面不一致",
                    new BusinessException(ResultCode.TICKET_VERIFY_INFO_MISMATCH));
        }
        if (!ticketVerifyPersistenceService.tryVerify(ticket.getId(), ticket.getTicketCode(), ticket.getOrderNumber(), operatorId,
                nullToEmpty(clientIp), now)) {
            Ticket latest = ticketRepository.findByTicketCode(code).orElse(ticket);
            fail(code, latest.getId(), latest.getOrderNumber(), operatorId, clientIp, true,
                    Objects.equals(latest.getStatus(), Ticket.STATUS_USED)
                            ? TicketVerifyLog.RESULT_ALREADY_USED : TicketVerifyLog.RESULT_INVALID_STATUS,
                    String.valueOf(Objects.equals(latest.getStatus(), Ticket.STATUS_USED)
                            ? ResultCode.TICKET_ALREADY_USED.getCode() : ResultCode.TICKET_STATUS_INVALID.getCode()),
                    "电子票已被其他请求核销或状态已变化",
                    new BusinessException(Objects.equals(latest.getStatus(), Ticket.STATUS_USED)
                            ? ResultCode.TICKET_ALREADY_USED : ResultCode.TICKET_STATUS_INVALID));
        }
        return new VerifiedTicket(ticket, now);
    }

    @Override
    public RevokedTicket revoke(String qrContent, String ticketCode, String reason, String clientIp) {
        UserContext.requireAdmin();
        Long operatorId = UserContext.requireUserId();
        String code = resolveCode(qrContent, ticketCode, operatorId, clientIp, false);
        Ticket ticket = ticketRepository.findByTicketCode(code).orElse(null);
        if (ticket == null) {
            fail(code, null, "", operatorId, clientIp, false, TicketVerifyLog.RESULT_NOT_FOUND,
                    String.valueOf(ResultCode.TICKET_NOT_FOUND.getCode()), "电子票不存在",
                    new BusinessException(ResultCode.TICKET_NOT_FOUND));
        }
        LocalDateTime now = LocalDateTime.now();
        if (!Objects.equals(ticket.getStatus(), Ticket.STATUS_USED)) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, false,
                    TicketVerifyLog.RESULT_INVALID_STATUS, String.valueOf(ResultCode.TICKET_STATUS_INVALID.getCode()),
                    "仅已核销电子票可以撤销核销", new BusinessException(ResultCode.TICKET_STATUS_INVALID));
        }
        TicketVerifyLog verifiedLog = ticketVerifyLogRepository.findLatestSuccessVerify(ticket.getId()).orElse(null);
        if (verifiedLog == null) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, false,
                    TicketVerifyLog.RESULT_NOT_FOUND, String.valueOf(ResultCode.NOT_FOUND.getCode()),
                    "找不到原核销成功记录", new BusinessException(ResultCode.NOT_FOUND, "找不到原核销成功记录"));
        }
        if (!TicketVerifyPolicy.canRevoke(ticket.getShowTime(), verifiedLog.getCreateTime(), now,
                properties.getVerify().getRevokeWindowMinutes())) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, false,
                    TicketVerifyLog.RESULT_OUT_OF_WINDOW,
                    String.valueOf(ResultCode.TICKET_VERIFY_OUT_OF_WINDOW.getCode()),
                    "仅可在开演前且核销后 30 分钟内撤销核销",
                    new BusinessException(ResultCode.TICKET_VERIFY_OUT_OF_WINDOW,
                            "仅可在开演前且核销后 30 分钟内撤销核销"));
        }
        if (!ticketVerifyPersistenceService.tryRevoke(ticket.getId(), ticket.getTicketCode(), ticket.getOrderNumber(), operatorId,
                nullToEmpty(clientIp), verifiedLog.getId(), nullToEmpty(reason), now)) {
            fail(code, ticket.getId(), ticket.getOrderNumber(), operatorId, clientIp, false,
                    TicketVerifyLog.RESULT_INVALID_STATUS, String.valueOf(ResultCode.TICKET_STATUS_INVALID.getCode()),
                    "电子票状态已变化，无法撤销核销", new BusinessException(ResultCode.TICKET_STATUS_INVALID));
        }
        return new RevokedTicket(ticket, now, nullToEmpty(reason));
    }

    @Override
    public PageResult<TicketVerifyLog> records(String ticketCode, String result, Long operatorFilter,
                                               int page, int size) {
        Long operatorId = UserContext.requireUserId();
        String role = UserContext.getRole();
        if (!"ADMIN".equals(role) && !"CHECKER".equals(role)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "当前账号无权查看核销记录");
        }
        Long queryOperator = "ADMIN".equals(role) ? operatorFilter : operatorId;
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        return ticketVerifyLogRepository.page(ticketCode, result, queryOperator, safePage, safeSize);
    }

    private String resolveCode(String qrContent, String ticketCode, Long operatorId, String clientIp,
                               boolean verifyAction) {
        String code = null;
        if (StringUtils.hasText(qrContent)) {
            Optional<String> verified = signer.verify(qrContent.trim());
            if (verified.isEmpty()) {
                fail("", null, "", operatorId, clientIp, verifyAction, TicketVerifyLog.RESULT_NOT_FOUND,
                        "INVALID_QR", "二维码签名校验失败",
                        new BusinessException(ResultCode.TICKET_VERIFY_INFO_MISMATCH, "二维码无效或已被篡改"));
            }
            code = verified.get();
        }
        if (StringUtils.hasText(ticketCode)) {
            String manual = ticketCode.trim();
            if (code != null && !code.equals(manual)) {
                fail(manual, null, "", operatorId, clientIp, verifyAction, TicketVerifyLog.RESULT_ID_MISMATCH,
                        "TICKET_CODE_MISMATCH", "二维码与票号不一致",
                        new BusinessException(ResultCode.TICKET_VERIFY_INFO_MISMATCH, "二维码与票号不一致"));
            }
            code = manual;
        }
        if (code == null) {
            fail("", null, "", operatorId, clientIp, verifyAction, TicketVerifyLog.RESULT_NOT_FOUND,
                    "TICKET_CODE_REQUIRED", "缺少票码或二维码",
                    new BusinessException(ResultCode.PARAM_ERROR, "请提供二维码或票码"));
        }
        return code;
    }

    private void fail(String ticketCode, Long ticketId, String orderNumber, Long operatorId, String clientIp,
                      boolean verifyAction, String result, String failureCode, String reason,
                      RuntimeException error) {
        ticketVerifyLogRepository.save(TicketVerifyLog.builder().
                ticketId(ticketId).
                ticketCode(nullToEmpty(ticketCode)).
                orderNumber(nullToEmpty(orderNumber)).
                operatorId(operatorId).
                action(verifyAction ? TicketVerifyLog.ACTION_VERIFY : TicketVerifyLog.ACTION_REVOKE).
                result(result).
                failureCode(nullToEmpty(failureCode)).
                reason(nullToEmpty(reason)).
                clientIp(nullToEmpty(clientIp)).
                createTime(LocalDateTime.now()).
                build());
        throw error;
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
