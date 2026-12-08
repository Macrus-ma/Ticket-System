package com.ticket.user.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 购票人持久化对象。idNumber 存 AES-GCM 密文，idMasked 存脱敏值，二者都由仓储实现写入。
 */
@Getter
@Setter
@TableName("d_ticket_user")
public class TicketUserPO extends BasePO {

    private Long userId;

    private String name;

    private Integer idType;

    private String idNumber;

    private String idMasked;

    private String mobile;
}
