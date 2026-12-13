package com.ticket.order.domain.model;

import com.ticket.common.core.api.ResultCode;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.Arrays;

@Getter
@Setter
public class OrderRequest {

    public static final String REQUESTED = "REQUESTED";
    public static final String READY = "READY";
    public static final String CREATED = "CREATED";
    public static final String COMPENSATING = "COMPENSATING";
    public static final String FAILED = "FAILED";

    private String orderNumber;
    private Long userId;
    private String clientToken;
    private String fingerprint;
    private String commandJson;
    private String state;
    private Integer failureCode;
    private LocalDateTime nextAttemptAt;
    private LocalDateTime deadlineAt;

    public Order pendingOrder() {
        Order order = new Order();
        order.setOrderNumber(orderNumber);
        order.setUserId(userId);
        boolean failed = FAILED.equals(state);
        order.setPending(!failed);
        if (failed) {
            order.setFailureCode(failureCode);
            ResultCode reason = Arrays.stream(ResultCode.values()).
                    filter(code -> Integer.valueOf(code.getCode()).equals(failureCode)).
                    findFirst().
                    orElse(ResultCode.BUSINESS_ERROR);
            order.setFailureReason(reason.getMessage());
        }
        return order;
    }
}
