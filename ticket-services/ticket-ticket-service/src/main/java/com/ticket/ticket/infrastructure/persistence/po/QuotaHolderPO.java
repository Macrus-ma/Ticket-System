package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_ticket_quota_holder")
public class QuotaHolderPO extends BasePO {

    private String orderNumber;

    private Long ticketUserId;

    private Long userId;

    private Long programId;

    private Long showTimeId;

    private String holderName;

    private Integer idType;

    private String idLast4;

    private String idHash;

    private Integer state;

    private LocalDateTime expireAt;

    private Integer version;
}
