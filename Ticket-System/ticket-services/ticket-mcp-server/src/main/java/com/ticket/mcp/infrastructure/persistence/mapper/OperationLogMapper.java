package com.ticket.mcp.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.mcp.infrastructure.persistence.po.OperationLogPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 操作日志检索 Mapper。过滤条件全部可选，按时间倒序并限制条数，避免拉全表。
 */
@Mapper
public interface OperationLogMapper extends BaseMapper<OperationLogPO> {

    @Select("""
            <script>
            SELECT id, service_name, level, logger, trace_id, user_id, message, create_time
            FROM d_operation_log
            WHERE deleted = 0
            <if test="keyword != null and keyword != ''">
                AND message LIKE CONCAT('%', #{keyword}, '%')
            </if>
            <if test="level != null and level != ''">
                AND level = #{level}
            </if>
            <if test="traceId != null and traceId != ''">
                AND trace_id = #{traceId}
            </if>
            ORDER BY create_time DESC
            LIMIT #{limit}
            </script>
            """)
    List<OperationLogPO> searchLogs(@Param("keyword") String keyword,
                                    @Param("level") String level,
                                    @Param("traceId") String traceId,
                                    @Param("limit") int limit);
}
