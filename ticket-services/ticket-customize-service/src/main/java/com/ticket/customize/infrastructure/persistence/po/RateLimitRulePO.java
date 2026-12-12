package com.ticket.customize.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 限流规则 PO。create_time/update_time/deleted 由 BasePO 统一维护，不进领域模型。
 */
@Getter
@Setter
@TableName("d_rate_limit_rule")
public class RateLimitRulePO extends BasePO {

    private String name;

    /** 多个 Ant 路径用换行分隔存储：VARCHAR 一列即可，读出来再 split（逗号也兼容） */
    private String paths;

    private String dimension;

    /** 窗口内允许请求数。列名 limit_count 因为 LIMIT 是 SQL 关键字 */
    private Integer limitCount;

    private Integer windowSeconds;

    /** 越小越先匹配，与网关轮询后重排的顺序一致 */
    private Integer priority;

    /** 1 启用 / 0 停用（TINYINT），停用规则不写 Redis */
    private Integer enabled;
}
