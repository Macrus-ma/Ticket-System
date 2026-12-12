package com.ticket.program.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 票档 PO。remain_stock 是数据库余量，扣减通过带条件的 CAS SQL 完成。
 */
@Getter
@Setter
@TableName("d_ticket_category")
public class TicketCategoryPO extends BasePO {

    private Long programId;
    private Long showTimeId;
    private String name;
    private BigDecimal price;
    private Integer totalStock;
    private Integer remainStock;
    private Integer version;
    private Integer status;
}
