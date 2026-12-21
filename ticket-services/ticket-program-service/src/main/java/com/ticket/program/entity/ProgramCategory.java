package com.ticket.program.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 节目分类。
 */
@Getter
@Setter
@TableName("d_program_category")
public class ProgramCategory extends BasePO {

    private String name;
    private Integer sort;
    private Integer status;
}
