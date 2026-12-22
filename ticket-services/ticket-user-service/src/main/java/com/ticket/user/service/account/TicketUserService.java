package com.ticket.user.service.account;

import com.ticket.user.dto.command.account.CreateTicketUserCommand;
import com.ticket.user.entity.account.TicketUser;

import java.util.List;

public interface TicketUserService {

    List<TicketUser> listMine();

    TicketUser create(CreateTicketUserCommand command);

    void delete(Long id);

    TicketUser getById(Long id);

    List<TicketUser> listByUserId(Long userId);

    List<TicketUser> listSelected(Long userId, List<Long> ids);
}
