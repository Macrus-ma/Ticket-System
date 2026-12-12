package com.ticket.pay.infrastructure.persistence.converter;

import com.ticket.api.pay.enums.PayStatus;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.infrastructure.persistence.po.PayBillPO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface PayBillConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "status", expression = "java(payBill.getStatus().getCode())")
    @Mapping(target = "tradeNumber", ignore = true)
    @Mapping(target = "payTime", ignore = true)
    @Mapping(target = "version", constant = "0")
    PayBillPO toPO(PayBill payBill);

    @Mapping(target = "status", expression = "java(toStatus(po.getStatus()))")
    PayBill toDomain(PayBillPO po);

    /** ticket-api 的 PayStatus 没有 of(code) 方法，这里做一次受控映射，未知值直接报错避免脏数据被静默放过 */
    default PayStatus toStatus(Integer code) {
        for (PayStatus status : PayStatus.values()) {
            if (status.getCode() == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知支付单状态：" + code);
    }
}
