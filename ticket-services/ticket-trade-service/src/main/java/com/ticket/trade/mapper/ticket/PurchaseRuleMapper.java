package com.ticket.trade.mapper.ticket;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.ticket.PurchaseRule;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface PurchaseRuleMapper extends BaseMapper<PurchaseRule> {

    @Select("""
            SELECT program_id, max_per_account, max_per_id, verify_early_minutes, verify_late_minutes
            FROM d_ticket_purchase_rule WHERE program_id = #{programId}
            """)
    PurchaseRule findByProgramId(@Param("programId") Long programId);

    @Select("""
            SELECT program_id, max_per_account, max_per_id, verify_early_minutes, verify_late_minutes
            FROM d_ticket_purchase_rule ORDER BY program_id
            """)
    List<PurchaseRule> findAll();

    @Insert("""
            INSERT INTO d_ticket_purchase_rule
                (program_id, max_per_account, max_per_id, verify_early_minutes, verify_late_minutes,
                 create_time, update_time)
            VALUES (#{programId}, #{maxPerAccount}, #{maxPerId}, #{verifyEarlyMinutes}, #{verifyLateMinutes},
                    NOW(), NOW())
            ON DUPLICATE KEY UPDATE
                max_per_account = VALUES(max_per_account),
                max_per_id = VALUES(max_per_id),
                verify_early_minutes = VALUES(verify_early_minutes),
                verify_late_minutes = VALUES(verify_late_minutes),
                update_time = NOW()
            """)
    int upsert(PurchaseRule rule);

    @Delete("DELETE FROM d_ticket_purchase_rule WHERE program_id = #{programId}")
    int deleteByProgramId(@Param("programId") Long programId);
}
