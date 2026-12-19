package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_ticket_verify_log")
public class TicketVerifyLogPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private Long ticketId;
    private String ticketCode;
    private String orderNumber;
    private Long operatorId;
    private Integer action;
    private String result;
    private String failureCode;
    private String reason;
    private Long relatedLogId;
    private String clientIp;
    private LocalDateTime createTime;
}
