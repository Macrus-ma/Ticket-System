package com.ticket.ticket.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_ticket_verifier_assignment")
public class TicketVerifierAssignmentPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private Long userId;
    private Long programId;
    private Long showTimeId;
    private Integer enabled;
    private Long createdBy;
    private LocalDateTime createTime;
}
