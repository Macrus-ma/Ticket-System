package com.ticket.agent.infrastructure.persistence.converter;

import com.ticket.agent.domain.model.ChatSession;
import com.ticket.agent.infrastructure.persistence.po.ChatSessionPO;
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
