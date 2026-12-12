package com.ticket.program.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 座位 PO。uk_program_seat(program_id, seat_no) 是座位号唯一约束。
 */
@Getter
@Setter
@TableName("d_seat")
public class SeatPO extends BasePO {

    private Long programId;
    private Long categoryId;
    private Long showTimeId;
    private String seatNo;
    private Integer rowNo;
    private Integer colNo;
    private String area;
    private BigDecimal price;
    private Integer sellStatus;
    private String orderNumber;
    private Integer version;
}
