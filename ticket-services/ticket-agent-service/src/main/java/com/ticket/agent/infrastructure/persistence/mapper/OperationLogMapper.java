package com.ticket.agent.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.StringUtils;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.agent.infrastructure.persistence.po.OperationLogPO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 操作日志 Mapper。过滤条件全部可选，命中 message/level/trace_id 索引；
 * 空白条件统一归一化为「不参与过滤」，条件式写法收敛在 eq(condition, ...) 里，调用方无需再判空。
 */
@Mapper
public interface OperationLogMapper extends BaseMapper<OperationLogPO> {

    default List<OperationLogPO> searchLogs(String keyword, String level, String traceId, int limit) {
        String messageKeyword = normalize(keyword);
        String normalizedLevel = normalize(level);
        String normalizedTraceId = normalize(traceId);
        return selectList(Wrappers.<OperationLogPO>lambdaQuery()
                .select(OperationLogPO::getId, OperationLogPO::getServiceName, OperationLogPO::getLevel,
                        OperationLogPO::getLogger, OperationLogPO::getTraceId, OperationLogPO::getUserId,
                        OperationLogPO::getMessage, OperationLogPO::getCreateTime)
                .like(messageKeyword != null, OperationLogPO::getMessage, messageKeyword)
                .eq(normalizedLevel != null, OperationLogPO::getLevel, normalizedLevel)
                .eq(normalizedTraceId != null, OperationLogPO::getTraceId, normalizedTraceId)
                .orderByDesc(OperationLogPO::getCreateTime)
                .last("LIMIT " + limit));
    }

    /** 空白过滤条件归一化为 null，避免把「一串空格」当成真实的模糊匹配词 */
    private static String normalize(String value) {
        return StringUtils.isNotBlank(value) ? value.trim() : null;
    }
}
