package com.ticket.order.infrastructure.persistence.converter;

import com.ticket.order.domain.model.ReconcileRecord;
import com.ticket.order.domain.reconcile.ReconcileFindingType;
import com.ticket.order.domain.reconcile.ReconcileSeverity;
import com.ticket.order.infrastructure.persistence.po.ReconcileRecordPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR,
        imports = {ReconcileFindingType.class, ReconcileSeverity.class})
public interface ReconcileRecordConverter {

    int MAX_DETAIL_LENGTH = 500;

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "detail", expression = "java(truncate(record.getDetail()))")
    ReconcileRecordPO toPO(ReconcileRecord record);

    @Mapping(target = "type", expression = "java(parseEnum(po.getType(), ReconcileFindingType.UNKNOWN))")
    @Mapping(target = "severity", expression = "java(parseEnum(po.getSeverity(), ReconcileSeverity.WARN))")
    ReconcileRecord toDomain(ReconcileRecordPO po);

    default <E extends Enum<E>> E parseEnum(String name, E fallback) {
        for (E value : fallback.getDeclaringClass().getEnumConstants()) {
            if (value.name().equals(name)) {
                return value;
            }
        }
        return fallback;
    }

    default String truncate(String detail) {
        if (detail == null) {
            return "";
        }
        return detail.length() <= MAX_DETAIL_LENGTH ? detail : detail.substring(0, MAX_DETAIL_LENGTH);
    }
}
