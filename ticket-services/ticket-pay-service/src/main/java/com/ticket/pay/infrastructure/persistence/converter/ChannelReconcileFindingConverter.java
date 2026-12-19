package com.ticket.pay.infrastructure.persistence.converter;

import com.ticket.pay.domain.reconcile.ChannelReconcileFinding;
import com.ticket.pay.domain.reconcile.ChannelReconcileFindingType;
import com.ticket.pay.domain.reconcile.ChannelReconcileSeverity;
import com.ticket.pay.infrastructure.persistence.po.ChannelReconcileFindingPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ChannelReconcileFindingConverter {

    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "findingType", expression = "java(finding.getFindingType() == null ? null : finding.getFindingType().name())")
    @Mapping(target = "severity", expression = "java(finding.getSeverity() == null ? null : finding.getSeverity().name())")
    ChannelReconcileFindingPO toPO(ChannelReconcileFinding finding);

    @Mapping(target = "findingType", expression = "java(parseType(po.getFindingType()))")
    @Mapping(target = "severity", expression = "java(parseSeverity(po.getSeverity()))")
    ChannelReconcileFinding toDomain(ChannelReconcileFindingPO po);

    default ChannelReconcileFindingType parseType(String value) {
        return value == null ? null : ChannelReconcileFindingType.valueOf(value);
    }

    default ChannelReconcileSeverity parseSeverity(String value) {
        return value == null ? null : ChannelReconcileSeverity.valueOf(value);
    }
}
