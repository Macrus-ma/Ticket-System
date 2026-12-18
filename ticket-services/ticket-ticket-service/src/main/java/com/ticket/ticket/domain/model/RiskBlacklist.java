package com.ticket.ticket.domain.model;

import java.time.LocalDateTime;

/**
 * 风控黑名单。subjectValue 在入库前按类型归一化：USER/IP 存原值，DEVICE/ID 存哈希。
 */
public record RiskBlacklist(
        Long id,
        String subjectType,
        String subjectValue,
        String reason,
        LocalDateTime expireAt,
        Boolean enabled
) {

    public static final String TYPE_USER = "USER";
    public static final String TYPE_DEVICE = "DEVICE";
    public static final String TYPE_IP = "IP";
    public static final String TYPE_ID = "ID";
}
