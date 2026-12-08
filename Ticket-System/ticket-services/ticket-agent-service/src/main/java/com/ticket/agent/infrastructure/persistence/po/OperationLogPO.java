package com.ticket.agent.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 操作日志表映射。仅读取，写入由各业务服务负责。
 */
@Getter
@Setter
@TableName("d_operation_log")
public class OperationLogPO extends BasePO {

    private String serviceName;

    private String level;

    private String logger;

    private String traceId;

    private Long userId;

    private String message;
}
