package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_ticket_change")
public class TicketChangePO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private String changeNo;
    private Long ticketId;
    private String ticketCode;
    private String orderNumber;
    private Long userId;
    private Long programId;
    private Long fromShowTimeId;
    private Long toShowTimeId;
    private Long fromCategoryId;
    private Long toCategoryId;
    private String fromCategoryName;
    private String toCategoryName;
    private LocalDateTime fromShowTime;
    private LocalDateTime toShowTime;
    private String fromSeatNo;
    private String toSeatNo;
    private String fromSeatInfo;
    private String toSeatInfo;
    private Integer status;
    private String failReason;
    private Integer retryCount;
    private LocalDateTime nextAttemptAt;
    private LocalDateTime completedAt;
    private LocalDateTime createTime;
}
