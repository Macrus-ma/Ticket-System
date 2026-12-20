package com.ticket.api.notification.event;

/**
 * 通知事件类型。新增类型时，通知消费者必须同步增加对应的渲染与落库处理。
 */
public enum NotificationEventType {

    /** 支付成功且电子票已生成；一个订单只发一条。 */
    TICKET_ISSUED,

    /** 按票退票成功；一张电子票只生成一个退款单，因此按退款单幂等。 */
    TICKET_REFUNDED,

    /** 电子票改签成功（含补差价或退差价）；按改签单幂等。 */
    TICKET_CHANGED,

    /** 出票失败后的整单自动退款成功；按自动退款单号幂等。 */
    TICKET_AUTO_REFUNDED,

    /** 出票失败后的整单自动退款最终失败；按自动退款单号幂等。 */
    TICKET_AUTO_REFUND_FAILED
}
