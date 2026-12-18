package com.ticket.order.application;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.order.application.OrderAdmissionContext;
import com.ticket.order.domain.model.Order;

public interface OrderService {

    Order create(OrderCreateCommand command);

    /** 带风控上下文的下单入口：验证码、设备、客户端 IP 不进入幂等命令与指纹 */
    Order create(OrderCreateCommand command, OrderAdmissionContext context);

    void cancel(String orderNumber);

    void markPaid(String orderNumber, OrderPaidCommand command);

    void markRefunded(String orderNumber);

    PayBillDTO createPayment(String orderNumber);
}
