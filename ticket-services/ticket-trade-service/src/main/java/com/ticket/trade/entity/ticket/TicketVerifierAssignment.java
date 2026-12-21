package com.ticket.trade.entity.ticket;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 核销员授权：programId=0 表示不限节目，showTimeId=0 表示不限场次；只按启用的授权放行。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_ticket_verifier_assignment")
public class TicketVerifierAssignment {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private Long programId;
    private Long showTimeId;
    private Integer enabled;
    private Long createdBy;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();
}
