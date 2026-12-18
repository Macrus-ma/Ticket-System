package com.ticket.ticket.application;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.repository.TicketChangeRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.ticket.infrastructure.config.TicketProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * 同价改签编排：仅同节目、同票档名、同价格、每票一次、开演前 2 小时截止。
 * 先按操作号幂等扣减目标场次库存并售出座位，再迁移限购额度、释放原场次库存与座位，
 * 最后在同一本地事务里替换票面场次/座位并标记改签成功；任一步失败按补偿/重试策略处理。
 */
@Service
public class TicketChangeService {

    private static final Logger log = LoggerFactory.getLogger(TicketChangeService.class);

    private final TicketRepository tickets;
    private final TicketChangeRepository changes;
    private final TicketChangePersistenceService persistence;
    private final ProgramClient programClient;
    private final QuotaReservationService quotaReservationService;
    private final TicketProperties properties;

    public TicketChangeService(TicketRepository tickets, TicketChangeRepository changes,
                               TicketChangePersistenceService persistence, ProgramClient programClient,
                               QuotaReservationService quotaReservationService, TicketProperties properties) {
        this.tickets = tickets;
        this.changes = changes;
        this.persistence = persistence;
        this.programClient = programClient;
        this.quotaReservationService = quotaReservationService;
        this.properties = properties;
    }

    public TicketChange requestChange(String ticketCode, Long userId, Long toShowTimeId, List<String> toSeatNos) {
        Ticket ticket = tickets.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权改签他人的电子票");
        }
        if (ticket.status() == Ticket.STATUS_CHANGING) {
            return changes.findLatestByTicketId(ticket.id()).
                    orElseThrow(() -> new BusinessException(ResultCode.TICKET_STATUS_INVALID, "改签处理中，请稍后查询"));
        }
        if (ticket.status() != Ticket.STATUS_VALID) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    ticket.status() == Ticket.STATUS_USED ? "已核销的电子票不能改签" : "当前电子票状态不支持改签");
        }
        if (ticket.changeCount() != null && ticket.changeCount() >= 1) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "每张电子票仅可改签一次");
        }
        LocalDateTime now = LocalDateTime.now();
        if (ticket.showTime() == null || !now.isBefore(ticket.showTime().minusHours(2))) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "开演前 2 小时已截止改签");
        }
        if (toShowTimeId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请选择改签目标场次");
        }
        if (Objects.equals(toShowTimeId, ticket.showTimeId())) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "改签需要选择不同的演出场次");
        }
        List<String> targetSeats = normalizeSeats(toSeatNos, ticket.seatNo());
        List<ShowTimeDTO> showTimes = RemoteResults.requireSuccess(programClient.listShowTimes(ticket.programId()));
        ShowTimeDTO targetShow = showTimes == null ? null : showTimes.stream().
                filter(show -> Objects.equals(show.id(), toShowTimeId)).
                findFirst().
                orElse(null);
        if (targetShow == null || !Integer.valueOf(1).equals(targetShow.status())
                || targetShow.showTime() == null || !targetShow.showTime().isAfter(now)) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "目标场次不存在或已停售");
        }
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(
                programClient.listCategories(ticket.programId()));
        TicketCategoryDTO targetCategory = categories == null ? null : categories.stream().
                filter(category -> Objects.equals(category.showTimeId(), toShowTimeId)).
                filter(category -> Objects.equals(category.name(), ticket.categoryName())).
                filter(category -> category.price() != null && ticket.price() != null
                        && category.price().compareTo(ticket.price()) == 0).
                findFirst().
                orElse(null);
        if (targetCategory == null) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    "目标场次没有同票档名且同价格的票，无法改签");
        }
        quotaReservationService.checkChangeQuota(ticket.orderNumber(), ticket.ticketUserId(), toShowTimeId,
                properties.getQuota().getMaxPerAccount(), properties.getQuota().getMaxPerId());
        String changeNo = nextChangeNo(ticket);
        TicketChange change = new TicketChange(null, changeNo, ticket.id(), ticket.ticketCode(),
                ticket.orderNumber(), ticket.userId(), ticket.programId(), ticket.showTimeId(), toShowTimeId,
                ticket.categoryId(), targetCategory.id(), ticket.categoryName(), targetCategory.name(),
                ticket.showTime(), targetShow.showTime(), ticket.seatNo(),
                targetSeats.isEmpty() ? null : targetSeats.getFirst(), ticket.seatInfo(),
                targetSeats.isEmpty() ? "未指定座位" : "改签座位待确认",
                TicketChange.STATUS_PROCESSING, "", 0, now, null, now);
        persistence.create(ticket, change);
        TicketChange saved = changes.findByChangeNo(changeNo).orElse(change);
        process(saved);
        return changes.findByChangeNo(changeNo).orElse(saved);
    }

    public List<ChangeOption> listChangeOptions(String ticketCode, Long userId) {
        Ticket ticket = tickets.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的电子票");
        }
        LocalDateTime now = LocalDateTime.now();
        if (ticket.status() != Ticket.STATUS_VALID || (ticket.changeCount() != null && ticket.changeCount() >= 1)
                || ticket.showTime() == null || !now.isBefore(ticket.showTime().minusHours(2))) {
            return List.of();
        }
        List<ShowTimeDTO> showTimes = RemoteResults.requireSuccess(programClient.listShowTimes(ticket.programId()));
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(
                programClient.listCategories(ticket.programId()));
        List<ChangeOption> options = new ArrayList<>();
        if (showTimes == null || categories == null) {
            return options;
        }
        for (ShowTimeDTO show : showTimes) {
            if (Objects.equals(show.id(), ticket.showTimeId()) || !Integer.valueOf(1).equals(show.status())
                    || show.showTime() == null || !show.showTime().isAfter(now)) {
                continue;
            }
            categories.stream().
                    filter(category -> Objects.equals(category.showTimeId(), show.id())).
                    filter(category -> Objects.equals(category.name(), ticket.categoryName())).
                    filter(category -> category.price() != null && ticket.price() != null
                            && category.price().compareTo(ticket.price()) == 0).
                    findFirst().
                    ifPresent(category -> options.add(new ChangeOption(show.id(), show.showTime(),
                            category.id(), category.name(), category.price())));
        }
        options.sort((left, right) -> left.showTime().compareTo(right.showTime()));
        return options;
    }

    public TicketChange getOwnedChange(String changeNo, Long userId) {
        TicketChange change = changes.findByChangeNo(changeNo).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "改签申请不存在"));
        if (!change.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的改签申请");
        }
        return change;
    }

    /** 推进改签任务；支付前已冻结票，失败时仅在确定未移动库存的情况下才恢复可入场 */
    public void process(TicketChange change) {
        if (change == null || change.status() != TicketChange.STATUS_PROCESSING) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        Ticket ticket = tickets.findByTicketCode(change.ticketCode()).orElse(null);
        if (ticket == null) {
            changes.markFailed(change.id(), "电子票不存在，无法完成改签", now);
            log.error("改签失败：电子票不存在 changeNo={} ticketCode={}", change.changeNo(), change.ticketCode());
            return;
        }
        StockDeductResult result;
        try {
            result = RemoteResults.requireSuccess(programClient.deductTicketStock(new TicketStockDeductRequest(
                    change.programId(), change.toCategoryId(), change.toShowTimeId(), 1, change.orderNumber(),
                    "CHD-" + change.changeNo(), seatList(change.toSeatNo()))));
        } catch (BusinessException e) {
            failChange(change, e.getMessage(), now);
            return;
        } catch (RuntimeException e) {
            scheduleRetry(change, "扣减目标场次库存结果待确认：" + e.getMessage(), now);
            return;
        }
        try {
            quotaReservationService.migrateForChange(change.orderNumber(), ticket.ticketUserId(),
                    change.fromShowTimeId(), change.toShowTimeId(),
                    properties.getQuota().getMaxPerAccount(), properties.getQuota().getMaxPerId());
        } catch (BusinessException e) {
            compensateTargetStockAndFail(change, e.getMessage(), now);
            return;
        } catch (RuntimeException e) {
            scheduleRetry(change, "迁移限购额度失败：" + e.getMessage(), now);
            return;
        }
        try {
            RemoteResults.requireSuccess(programClient.releaseTicketStock(new TicketStockReleaseRequest(
                    change.programId(), change.fromCategoryId(), change.fromShowTimeId(), 1,
                    change.orderNumber(), "CHR-" + change.changeNo(), seatList(change.fromSeatNo()))));
        } catch (RuntimeException e) {
            scheduleRetry(change, "释放原场次库存失败：" + e.getMessage(), now);
            return;
        }
        try {
            String seatInfo = buildSeatInfo(result, change.toSeatNo());
            LocalDateTime toShowTime = result.showTime() == null ? change.toShowTime() : result.showTime();
            Long toShowTimeId = result.showTimeId() == null ? change.toShowTimeId() : result.showTimeId();
            Long toCategoryId = result.categoryId() == null ? change.toCategoryId() : result.categoryId();
            String toCategoryName = StringUtils.hasText(result.categoryName())
                    ? result.categoryName() : change.toCategoryName();
            Ticket changedTicket = ticket.afterChange(toShowTimeId, toShowTime, toCategoryId, toCategoryName,
                    change.toSeatNo(), seatInfo);
            persistence.complete(change, changedTicket, now);
            log.info("改签成功 changeNo={} ticketCode={} toShowTime={}", change.changeNo(),
                    change.ticketCode(), toShowTime);
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签票面落库失败：" + e.getMessage(), now);
        }
    }

    private void failChange(TicketChange change, String reason, LocalDateTime now) {
        try {
            persistence.fail(change, reason, now);
            log.info("改签未成行，已恢复电子票可入场 changeNo={} reason={}", change.changeNo(), reason);
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签失败状态落库失败：" + reason, now);
        }
    }

    private void compensateTargetStockAndFail(TicketChange change, String reason, LocalDateTime now) {
        try {
            RemoteResults.requireSuccess(programClient.releaseTicketStock(new TicketStockReleaseRequest(
                    change.programId(), change.toCategoryId(), change.toShowTimeId(), 1,
                    change.orderNumber(), "CHDR-" + change.changeNo(), seatList(change.toSeatNo()))));
            failChange(change, reason, now);
        } catch (RuntimeException e) {
            scheduleRetry(change, "改签失败且退回目标场次库存失败：" + e.getMessage(), now);
        }
    }

    private void scheduleRetry(TicketChange change, String reason, LocalDateTime now) {
        int retries = (change.retryCount() == null ? 0 : change.retryCount()) + 1;
        long delaySeconds = Math.min(300L, 5L * Math.max(1, Math.min(retries, 60)));
        changes.markRetry(change.id(), retries, now.plusSeconds(delaySeconds), reason);
        log.warn("改签待重试 changeNo={} retry={} delay={}s reason={}", change.changeNo(), retries,
                delaySeconds, reason);
    }

    private String buildSeatInfo(StockDeductResult result, String targetSeatNo) {
        List<SeatDTO> seats = result.seats();
        if (seats != null && !seats.isEmpty()) {
            SeatDTO seat = seats.getFirst();
            return String.format("%s-%02d排-%02d座", seat.area(), seat.rowNo(), seat.colNo());
        }
        return StringUtils.hasText(targetSeatNo) ? "座位 " + targetSeatNo : "未指定座位";
    }

    private List<String> normalizeSeats(List<String> toSeatNos, String currentSeatNo) {
        List<String> requested = toSeatNos == null ? List.of() : toSeatNos.stream().
                filter(Objects::nonNull).
                map(String::trim).
                filter(value -> !value.isEmpty()).
                distinct().
                toList();
        int rawSize = toSeatNos == null ? 0 : toSeatNos.size();
        if (StringUtils.hasText(currentSeatNo)) {
            if (requested.size() != 1 || requested.size() != rawSize) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "有座票改签必须且只能选择一个目标座位");
            }
            return requested;
        }
        if (!requested.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "无座票改签不能选择座位");
        }
        return List.of();
    }

    private List<String> seatList(String seatNo) {
        return StringUtils.hasText(seatNo) ? List.of(seatNo) : List.of();
    }

    private String nextChangeNo(Ticket ticket) {
        String random = UUID.randomUUID().toString().replace("-", "").
                substring(0, 6).toUpperCase(Locale.ROOT);
        return "CHG" + ticket.ticketCode() + "-" + random;
    }

    public record ChangeOption(Long showTimeId, LocalDateTime showTime, Long categoryId,
                               String categoryName, BigDecimal price) {
    }
}
