package com.ticket.user.entity.basedata;

import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 地区表持久化对象。审计字段由 BasePO 与自动填充处理器维护。
 */
@JsonIgnoreProperties({"createTime", "updateTime", "deleted"})
@Getter
@Setter
@TableName("d_area")
public class Area extends BasePO {

    private Long parentId;

    private String name;

    private Integer type;

    private String code;

    private Integer hot;

    private Integer sort;
}
