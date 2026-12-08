package com.ticket.agent.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.agent.infrastructure.persistence.po.AiTracePO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

/**
 * AI 调用链路 Mapper。当日统计走 create_time 索引，避免把一天的明细全量取到应用内存。
 */
@Mapper
public interface AiTraceMapper extends BaseMapper<AiTracePO> {

    @Select("""
            SELECT COUNT(*)                                        AS totalCount,
                   COALESCE(SUM(success), 0)                       AS successCount,
                   CAST(COALESCE(AVG(latency_ms), 0) AS SIGNED)    AS avgLatencyMs,
                   COALESCE(SUM(total_tokens), 0)                  AS totalTokens
            FROM d_ai_trace
            WHERE deleted = 0
              AND create_time >= #{begin}
            """)
    TodayStatsRow selectTodayStats(@Param("begin") LocalDateTime begin);
}
