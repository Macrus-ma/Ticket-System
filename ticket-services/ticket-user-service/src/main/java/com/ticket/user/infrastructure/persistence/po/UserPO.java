package com.ticket.user.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 用户表持久化对象。审计字段（create_time/update_time/deleted）由 BasePO 与自动填充处理器维护。
 */
@Getter
@Setter
@TableName("d_user")
public class UserPO extends BasePO {

    private String mobile;

    private String password;

    private String nickName;

    private String avatar;

    private String email;

    private String role;

    private Integer status;
}
