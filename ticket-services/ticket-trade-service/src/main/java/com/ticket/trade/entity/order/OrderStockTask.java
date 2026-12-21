package com.ticket.trade.entity.order;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class OrderStockTask {

    public static final String CONFIRM = "CONFIRM";
    public static final String RELEASE = "RELEASE";

    private String orderNumber;
    private String operation;
    private Long programId;
    private Long categoryId;
    private Integer quantity;
    private String traceparent;
}
