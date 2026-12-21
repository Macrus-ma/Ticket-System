package com.ticket.trade.rule.ticket;

import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.trade.entity.ticket.Ticket;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;

/** 改签申请和可选场次查询必须使用同一套准入规则。 */
public final class TicketChangePolicy {

    private static final int MAX_CHANGES = 1;
    private static final int CUTOFF_HOURS = 2;

    private TicketChangePolicy() {
    }

    public static Optional<String> rejectionReason(Ticket ticket, LocalDateTime now) {
        if (ticket.getStatus() != Ticket.STATUS_VALID) {
            return Optional.of(ticket.getStatus() == Ticket.STATUS_USED
                    ? "已核销的电子票不能改签" : "当前电子票状态不支持改签");
        }
        if (ticket.getChangeCount() != null && ticket.getChangeCount() >= MAX_CHANGES) {
            return Optional.of("每张电子票仅可改签一次");
        }
        if (ticket.getShowTime() == null || !now.isBefore(ticket.getShowTime().minusHours(CUTOFF_HOURS))) {
            return Optional.of("开演前 2 小时已截止改签");
        }
        return Optional.empty();
    }

    public static boolean isAvailable(ShowTimeDTO show, LocalDateTime now) {
        return show != null && Integer.valueOf(1).equals(show.status())
                && show.showTime() != null && show.showTime().isAfter(now);
    }

    public static Optional<String> targetRejectionReason(Ticket ticket, Long showTimeId, TicketCategoryDTO category) {
        if (category == null || !Integer.valueOf(1).equals(category.status()) || category.price() == null) {
            return Optional.of("目标票档不存在或已停售");
        }
        if (category.remainStock() != null && category.remainStock() <= 0) {
            return Optional.of("目标票档已售罄");
        }
        if (Objects.equals(showTimeId, ticket.getShowTimeId())
                && Objects.equals(category.id(), ticket.getCategoryId())) {
            return Optional.of("改签需要选择不同的场次或票档");
        }
        return Optional.empty();
    }
}
