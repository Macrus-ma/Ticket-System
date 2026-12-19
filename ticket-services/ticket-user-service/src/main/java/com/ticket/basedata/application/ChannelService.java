package com.ticket.basedata.application;

import com.ticket.basedata.application.command.ChannelSaveCommand;
import com.ticket.basedata.domain.model.Channel;

import java.util.List;

public interface ChannelService {

    List<Channel> listAll();

    Channel getByCode(String code);

    Long create(ChannelSaveCommand command);

    void update(Long id, ChannelSaveCommand command);

    void delete(Long id);

    void refreshChannelCache();
}
