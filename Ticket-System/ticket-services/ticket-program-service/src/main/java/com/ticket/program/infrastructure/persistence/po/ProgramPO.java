package com.ticket.program.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 节目 PO。与领域模型分离：deleted/create_time 等持久化字段不进入 domain。
 */
@Getter
@Setter
@TableName("d_program")
public class ProgramPO extends BasePO {

    private String title;
    private String subtitle;
    private Long categoryId;
    private Long areaId;
    private String cityName;
    private String venueName;
    private LocalDateTime showTime;
    private String posterUrl;
    private String description;
    private BigDecimal minPrice;
    private BigDecimal maxPrice;
    private Integer status;
}
