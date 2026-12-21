package com.ticket.trade.service.impl.ticket;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.repository.ticket.TicketChangeRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.rule.ticket.TicketChangePolicy;
import com.ticket.trade.service.ticket.TicketChangeQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class TicketChangeQueryServiceImpl implements TicketChangeQueryService {

    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final TicketRepository ticketRepository;
    private final TicketChangeRepository ticketChangeRepository;
    private final ProgramClient programClient;

    @Override
    public List<ChangeOption> listChangeOptions(String ticketCode, Long userId) {
        Ticket ticket = ticketRepository.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的电子票");
        }
        LocalDateTime now = LocalDateTime.now();
        if (TicketChangePolicy.rejectionReason(ticket, now).isPresent()) {
            return List.of();
        }
        List<ShowTimeDTO> showTimes = RemoteResults.requireSuccess(programClient.listShowTimes(ticket.getProgramId()));
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(
                programClient.listCategories(ticket.getProgramId()));
        List<ChangeOption> options = new ArrayList<>();
        if (showTimes == null || categories == null) {
            return options;
        }
        BigDecimal fromPrice = ticket.getPrice() == null ? ZERO : ticket.getPrice();
        for (ShowTimeDTO show : showTimes) {
            if (!TicketChangePolicy.isAvailable(show, now)) {
                continue;
            }
            for (TicketCategoryDTO category : categories) {
                if (!Objects.equals(category.showTimeId(), show.id())
                        || TicketChangePolicy.targetRejectionReason(ticket, show.id(), category).isPresent()) {
                    continue;
                }
                options.add(new ChangeOption(show.id(), show.showTime(), category.id(), category.name(),
                        category.price(), category.price().subtract(fromPrice)));
            }
        }
        options.sort(Comparator.comparing(ChangeOption::showTime).thenComparing(ChangeOption::categoryId));
        return options;
    }

    @Override
    public TicketChange getOwnedChange(String changeNo, Long userId) {
        TicketChange change = ticketChangeRepository.findByChangeNo(changeNo).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "改签申请不存在"));
        if (!change.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的改签申请");
        }
        return change;
    }
}
