package com.ticket.api.notification.event;

/**
 * 通知事件类型。新增类型时，通知消费者必须同步增加对应的渲染与落库处理。
 */
public enum NotificationEventType {

    /** 支付成功且电子票已生成；一个订单只发一条。 */
    TICKET_ISSUED
}
