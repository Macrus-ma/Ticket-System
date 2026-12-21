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
 * 实名限购额度占用记录，每张票一行。
 * 状态流转：HELD → CONFIRMED（出票成功）；HELD → RELEASED（取消/超时/补偿/过期）；
 * CONFIRMED → RELEASED（退票成功）。改签时同一行切换场次并同步迁移两个维度的计数。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_ticket_quota_holder")
public class QuotaHolder extends BasePO {

    private String orderNumber;
    private Long ticketUserId;
    private Long userId;
    private Long programId;
    private Long showTimeId;
    @Builder.Default
    private String holderName = "";
    @Builder.Default
    private Integer idType = 1;
    @Builder.Default
    private String idLast4 = "";
    private String idHash;
    private Integer state;
    private LocalDateTime expireAt;
    @Builder.Default
    private Integer version = 0;

    public static final int STATE_HELD = 1;
    public static final int STATE_CONFIRMED = 2;
    public static final int STATE_RELEASED = 3;
}
