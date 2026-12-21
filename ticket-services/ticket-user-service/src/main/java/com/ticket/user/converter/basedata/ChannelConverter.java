package com.ticket.user.converter.basedata;

import com.ticket.user.entity.basedata.Channel;
import com.ticket.user.entity.po.basedata.ChannelPO;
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
