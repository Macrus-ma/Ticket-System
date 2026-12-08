package com.ticket.basedata.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 渠道表持久化对象。审计字段由 BasePO 与自动填充处理器维护。
 */
@Getter
@Setter
@TableName("d_channel")
public class ChannelPO extends BasePO {

    /** 渠道编码，唯一索引 uk_code */
    private String code;

    private String name;

    /** 验签公钥（PEM 格式 RSA 公钥，TEXT） */
    private String signPublicKey;

    /** 渠道 token 密钥，属敏感字段，任何对外响应都不得返回 */
    private String tokenSecret;

    private Integer status;
}
