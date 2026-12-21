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
 * 核销/撤销审计记录。成功与失败都落库；撤销记录通过 relatedLogId 关联原核销记录。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_ticket_verify_log")
public class TicketVerifyLog {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long ticketId;
    @Builder.Default
    private String ticketCode = "";
    @Builder.Default
    private String orderNumber = "";
    private Long operatorId;
    private Integer action;
    private String result;
    @Builder.Default
    private String failureCode = "";
    @Builder.Default
    private String reason = "";
    private Long relatedLogId;
    @Builder.Default
    private String clientIp = "";
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();

    public static final int ACTION_VERIFY = 1;
    public static final int ACTION_REVOKE = 2;
    public static final String RESULT_SUCCESS = "SUCCESS";
    public static final String RESULT_REVERSED = "REVERSED";
    public static final String RESULT_ALREADY_USED = "ALREADY_USED";
    public static final String RESULT_ID_MISMATCH = "ID_MISMATCH";
    public static final String RESULT_OUT_OF_WINDOW = "OUT_OF_WINDOW";
    public static final String RESULT_NO_PERMISSION = "NO_PERMISSION";
    public static final String RESULT_NOT_FOUND = "NOT_FOUND";
    public static final String RESULT_INVALID_STATUS = "INVALID_STATUS";
}
