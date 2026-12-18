package com.ticket.ticket.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.ticket.infrastructure.persistence.po.RiskDecisionPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

@Mapper
public interface RiskDecisionMapper extends BaseMapper<RiskDecisionPO> {

    @Select("SELECT COUNT(*) FROM d_risk_decision WHERE client_ip = #{clientIp} AND create_time >= #{since}")
    int countByClientIpSince(@Param("clientIp") String clientIp, @Param("since") LocalDateTime since);

    @Select("""
            SELECT COUNT(DISTINCT t.user_id) FROM (
                SELECT user_id FROM d_risk_decision
                WHERE device_hash = #{deviceHash} AND create_time >= #{since}
                UNION
                SELECT #{currentUserId}
            ) t
            """)
    int countDistinctUsersByDeviceSince(@Param("deviceHash") String deviceHash,
                                        @Param("currentUserId") Long currentUserId,
                                        @Param("since") LocalDateTime since);
}
