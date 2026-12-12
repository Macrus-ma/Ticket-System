package com.ticket.program.infrastructure.persistence.converter;

import com.ticket.program.domain.model.StockLog;
import com.ticket.program.infrastructure.persistence.po.StockLogPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface StockLogConverter {

    // 审计字段由 MyBatis-Plus 在写入时填充。
    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    StockLogPO toPO(StockLog stockLog);

    StockLog toDomain(StockLogPO po);
}
