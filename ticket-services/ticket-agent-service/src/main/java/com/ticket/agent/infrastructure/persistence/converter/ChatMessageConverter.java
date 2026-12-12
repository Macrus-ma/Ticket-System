package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.infrastructure.persistence.po.ChatMessagePO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ChatMessageConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "tokenCount", defaultValue = "0")
    ChatMessagePO toPO(ChatMessage chatMessage);

    ChatMessage toDomain(ChatMessagePO po);
}
