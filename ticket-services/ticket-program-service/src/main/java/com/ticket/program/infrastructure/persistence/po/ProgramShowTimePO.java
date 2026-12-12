package com.ticket.program.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 演出场次 PO。
 */
@Getter
@Setter
@TableName("d_program_show_time")
public class ProgramShowTimePO extends BasePO {

    private Long programId;
    private LocalDateTime showTime;
    private Integer status;
}
