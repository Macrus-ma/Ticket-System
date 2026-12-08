package com.ticket.basedata.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 地区表持久化对象。审计字段由 BasePO 与自动填充处理器维护。
 */
@Getter
@Setter
@TableName("d_area")
public class AreaPO extends BasePO {

    private Long parentId;

    private String name;

    private Integer type;

    private String code;

    private Integer hot;

    private Integer sort;
}
