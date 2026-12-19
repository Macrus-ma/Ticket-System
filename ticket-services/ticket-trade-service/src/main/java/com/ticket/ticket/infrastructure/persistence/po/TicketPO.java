package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_ticket")
public class TicketPO extends BasePO {

    private String ticketCode;
    private String orderNumber;
    private Long ticketUserId;
    private Long userId;
    private Long programId;
    private Long showTimeId;
    private Long categoryId;
    private String categoryName;
    private String programTitle;
    private String venueName;
    private LocalDateTime showTime;
    private String seatNo;
    private String seatInfo;
    private BigDecimal price;
    private String holderName;
    private Integer idType;
    private String idLast4;
    private String idHash;
    private Integer status;
    private Integer changeCount;
    private LocalDateTime issuedAt;
    private LocalDateTime usedAt;
    private LocalDateTime refundedAt;
    private Integer version;
}
