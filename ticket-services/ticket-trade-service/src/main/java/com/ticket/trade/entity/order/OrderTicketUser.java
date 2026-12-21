package com.ticket.trade.entity.order;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 订单购票人快照。证件号只保存脱敏后的值，避免订单服务成为敏感信息泄露入口。
 */
@Getter
@Setter
@NoArgsConstructor
@TableName("d_order_ticket_user")
public class OrderTicketUser extends BasePO {

    private Long orderId;
    private String orderNumber;
    private Long ticketUserId;
    private String name;
    private String idNumber;
    private String seatInfo;
    private String seatNo;

    public OrderTicketUser(Long ticketUserId, String name, String idNumber, String seatInfo, String seatNo) {
        this(null, null, ticketUserId, name, idNumber, seatInfo, seatNo);
    }

    @Builder
    public OrderTicketUser(Long orderId, String orderNumber, Long ticketUserId, String name, String idNumber,
                           String seatInfo, String seatNo) {
        this.orderId = orderId;
        this.orderNumber = orderNumber;
        this.ticketUserId = ticketUserId;
        this.name = name;
        this.idNumber = maskIdNumber(idNumber);
        this.seatInfo = seatInfo;
        this.seatNo = seatNo;
    }

    /** 写入与读取都按旧快照语义再脱敏一次；已脱敏的库内值再次处理结果保持不变。 */
    public void setIdNumber(String idNumber) {
        this.idNumber = maskIdNumber(idNumber);
    }

    private static String maskIdNumber(String idNumber) {
        if (idNumber == null) {
            return "";
        }
        if (idNumber.length() <= 7) {
            return "*".repeat(idNumber.length());
        }
        return idNumber.substring(0, 3) + "********" + idNumber.substring(idNumber.length() - 4);
    }
}
