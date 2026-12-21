package com.ticket.trade.entity.order;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_order_request")
public class OrderRequest {

    public static final String ADMITTING = "ADMITTING";
    public static final String CHALLENGED = "CHALLENGED";
    public static final String REQUESTED = "REQUESTED";
    public static final String CREATED = "CREATED";
    public static final String COMPENSATING = "COMPENSATING";
    public static final String FAILED = "FAILED";

    @TableId(value = "order_number", type = IdType.INPUT)
    private String orderNumber;
    private Long userId;
    private String clientToken;
    private String fingerprint;
    private String commandJson;
    private String state;
    private Integer failureCode;
    private LocalDateTime nextAttemptAt;
    private LocalDateTime deadlineAt;
}
