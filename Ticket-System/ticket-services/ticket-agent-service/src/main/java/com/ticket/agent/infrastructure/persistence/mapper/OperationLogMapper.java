package com.ticket.agent.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.agent.infrastructure.persistence.po.OperationLogPO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 操作日志 Mapper。过滤条件全部可选，命中 message/level/trace_id 索引。
 */
@Mapper
public interface OperationLogMapper extends BaseMapper<OperationLogPO> {

    default List<OperationLogPO> searchLogs(String keyword, String level, String traceId, int limit) {
        return selectList(Wrappers.<OperationLogPO>lambdaQuery()
                .select(OperationLogPO::getId, OperationLogPO::getServiceName, OperationLogPO::getLevel,
                        OperationLogPO::getLogger, OperationLogPO::getTraceId, OperationLogPO::getUserId,
                        OperationLogPO::getMessage, OperationLogPO::getCreateTime)
                .like(keyword != null && !keyword.isEmpty(), OperationLogPO::getMessage, keyword)
                .eq(level != null && !level.isEmpty(), OperationLogPO::getLevel, level)
                .eq(traceId != null && !traceId.isEmpty(), OperationLogPO::getTraceId, traceId)
                .orderByDesc(OperationLogPO::getCreateTime)
                .last("LIMIT " + limit));
    }
}
