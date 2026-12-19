package com.ticket.basedata.infrastructure.persistence.converter;

import com.ticket.basedata.domain.model.Channel;
import com.ticket.basedata.infrastructure.persistence.po.ChannelPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ChannelConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    ChannelPO toPO(Channel channel);

    Channel toDomain(ChannelPO po);
}
