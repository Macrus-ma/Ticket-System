package com.ticket.order.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 订单购票人快照 PO。
 */
@Getter
@Setter
@TableName("d_order_ticket_user")
public class OrderTicketUserPO extends BasePO {

    private Long orderId;
    private String orderNumber;
    private Long ticketUserId;
    private String name;
    private String idNumber;
    private String seatInfo;
    private String seatNo;
}
