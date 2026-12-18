package com.ticket.user.application;

import com.ticket.user.application.command.CreateTicketUserCommand;
import com.ticket.user.domain.model.TicketUser;

import java.util.List;

public interface TicketUserService {

    List<TicketUser> listMine();

    TicketUser create(CreateTicketUserCommand command);

    void delete(Long id);

    TicketUser getById(Long id);

    List<TicketUser> listByUserId(Long userId);
}
