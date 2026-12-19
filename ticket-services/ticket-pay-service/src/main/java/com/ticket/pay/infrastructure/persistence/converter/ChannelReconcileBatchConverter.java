package com.ticket.pay.infrastructure.persistence.converter;

import com.ticket.pay.domain.reconcile.ChannelReconcileBatch;
import com.ticket.pay.domain.reconcile.ChannelReconcileSource;
import com.ticket.pay.domain.reconcile.ChannelReconcileStatus;
import com.ticket.pay.infrastructure.persistence.po.ChannelReconcileBatchPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ChannelReconcileBatchConverter {

    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "source", expression = "java(batch.getSource() == null ? null : batch.getSource().name())")
    @Mapping(target = "status", expression = "java(batch.getStatus() == null ? null : batch.getStatus().name())")
    ChannelReconcileBatchPO toPO(ChannelReconcileBatch batch);

    @Mapping(target = "source", expression = "java(parseSource(po.getSource()))")
    @Mapping(target = "status", expression = "java(parseStatus(po.getStatus()))")
    ChannelReconcileBatch toDomain(ChannelReconcileBatchPO po);

    default ChannelReconcileSource parseSource(String value) {
        return value == null ? null : ChannelReconcileSource.valueOf(value);
    }

    default ChannelReconcileStatus parseStatus(String value) {
        return value == null ? null : ChannelReconcileStatus.valueOf(value);
    }
}
