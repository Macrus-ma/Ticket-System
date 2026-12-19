package com.ticket.pay.infrastructure.persistence.converter;

import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.infrastructure.persistence.po.RefundBillPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface RefundBillConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "nextAttemptAt", ignore = true)
    @Mapping(target = "refundTime", ignore = true)
    @Mapping(target = "orderSynchronized", ignore = true)
    @Mapping(target = "reason", defaultExpression = "java(\"\")")
    RefundBillPO toPO(RefundBill refundBill);

    @Mapping(target = "orderSynchronized", defaultValue = "false")
    @Mapping(target = "refundScene", defaultValue = "1")
    @Mapping(target = "aggregateFlag", defaultValue = "0")
    @Mapping(target = "successAmount", ignore = true)
    RefundBill toDomain(RefundBillPO po);
}
