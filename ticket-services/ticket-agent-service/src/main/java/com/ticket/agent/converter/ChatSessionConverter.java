package com.ticket.agent.converter;

import com.ticket.agent.entity.ChatSession;
import com.ticket.agent.entity.po.ChatSessionPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ChatSessionConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    ChatSessionPO toPO(ChatSession chatSession);

    ChatSession toDomain(ChatSessionPO po);
}
