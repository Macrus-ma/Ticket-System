package com.ticket.user.infrastructure.persistence.converter;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.user.domain.model.TicketUser;
import com.ticket.user.infrastructure.persistence.po.TicketUserPO;
import com.ticket.user.infrastructure.security.AesGcmCipher;
import org.mapstruct.Context;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface TicketUserConverter {

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "idNumber", expression = "java(cipher.encrypt(ticketUser.idNumber()))")
    TicketUserPO toPO(TicketUser ticketUser, @Context AesGcmCipher cipher);

    @Mapping(target = "idNumber", expression = "java(decrypt(po.getIdNumber(), cipher))")
    TicketUser toDomain(TicketUserPO po, @Context AesGcmCipher cipher);

    default String decrypt(String encrypted, AesGcmCipher cipher) {
        if (encrypted == null || encrypted.isBlank()) {
            return "";
        }
        try {
            return cipher.decrypt(encrypted);
        } catch (IllegalStateException e) {
            // 解密失败通常是 DATA_KEY 与写入时不一致，必须给出可操作提示，不能把密文当成明文返回
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "证件号解密失败，请检查 ticket.security.data-key（DATA_KEY）是否与写入时一致");
        }
    }
}
