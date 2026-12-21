package com.ticket.user.service.basedata;

import com.ticket.user.dto.command.basedata.ChannelSaveCommand;
import com.ticket.user.entity.basedata.Channel;

import java.util.List;

public interface ChannelService {

    List<Channel> listAll();

    Channel getByCode(String code);

    Long create(ChannelSaveCommand command);

    void update(Long id, ChannelSaveCommand command);

    void delete(Long id);

    void refreshChannelCache();
}
