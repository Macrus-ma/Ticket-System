package com.ticket.trade.mapper.ticket;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.ticket.RiskBlacklist;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface RiskBlacklistMapper extends BaseMapper<RiskBlacklist> {

    @Insert("""
            INSERT INTO d_risk_blacklist
                (id, subject_type, subject_value, reason, expire_at, enabled, create_time, update_time, deleted)
            VALUES (#{id}, #{subjectType}, #{subjectValue}, #{reason}, #{expireAt}, 1, NOW(), NOW(), 0)
            ON DUPLICATE KEY UPDATE
                reason = VALUES(reason),
                expire_at = VALUES(expire_at),
                enabled = 1,
                deleted = 0,
                update_time = NOW()
            """)
    int upsert(RiskBlacklist blacklist);

    @Delete("DELETE FROM d_risk_blacklist WHERE id = #{id}")
    int physicalDelete(@Param("id") Long id);
}
