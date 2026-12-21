package com.ticket.trade.entity.ticket;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 风控黑名单。subjectValue 在入库前按类型归一化：USER/IP 存原值，DEVICE/ID 存哈希。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_risk_blacklist")
public class RiskBlacklist extends BasePO {

    private String subjectType;
    private String subjectValue;
    @Builder.Default
    private String reason = "";
    private LocalDateTime expireAt;
    @Builder.Default
    private Boolean enabled = true;

    public static final String TYPE_USER = "USER";
    public static final String TYPE_DEVICE = "DEVICE";
    public static final String TYPE_IP = "IP";
    public static final String TYPE_ID = "ID";
}
