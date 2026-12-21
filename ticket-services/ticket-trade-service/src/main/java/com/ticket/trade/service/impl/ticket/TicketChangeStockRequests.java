package com.ticket.trade.service.impl.ticket;

import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.trade.entity.ticket.TicketChange;
import org.springframework.util.StringUtils;

import java.util.List;

/** 改签库存操作号跨重试保持一致。补款超时和业务拒绝共用同一目标库存释放操作。 */
final class TicketChangeStockRequests {

    private TicketChangeStockRequests() {
    }

    static TicketStockDeductRequest deductTarget(TicketChange change) {
        return new TicketStockDeductRequest(change.getProgramId(), change.getToCategoryId(),
                change.getToShowTimeId(), 1, change.getOrderNumber(), "CHD-" + change.getChangeNo(),
                seatList(change.getToSeatNo()));
    }

    static TicketStockReleaseRequest releaseTarget(TicketChange change) {
        return new TicketStockReleaseRequest(change.getProgramId(), change.getToCategoryId(),
                change.getToShowTimeId(), 1, change.getOrderNumber(), "CHDR-" + change.getChangeNo(),
                seatList(change.getToSeatNo()));
    }

    static TicketStockReleaseRequest releaseOriginal(TicketChange change) {
        return new TicketStockReleaseRequest(change.getProgramId(), change.getFromCategoryId(),
                change.getFromShowTimeId(), 1, change.getOrderNumber(), "CHR-" + change.getChangeNo(),
                seatList(change.getFromSeatNo()));
    }

    private static List<String> seatList(String seatNo) {
        return StringUtils.hasText(seatNo) ? List.of(seatNo) : List.of();
    }
}
